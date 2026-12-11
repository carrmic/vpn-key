package com.ontop.vpnkey;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Toggles Windscribe from a remote key without the user leaving their app.
 *
 * Flow: opaque cover card -> launch Windscribe -> click its ON/OFF switch -> double Back
 * (Windscribe's own "press back again to exit") -> corner card while the tunnel flips and the
 * public IP changes -> "VPN is ON · x.x.x.x" for a few seconds.
 *
 * Triggers: the configured remote key (filtered here), a launch by the Shield's Menu-button
 * mapping (MainActivity forwards it as TRIGGER), or {@code am broadcast -a com.ontop.vpnkey.TOGGLE}.
 * A TRIGGER honours the "trigger key action" setting: toggle at once, or show the current state
 * and wait for OK (Back/anything else leaves the VPN alone).
 */
public class VpnKeyService extends AccessibilityService {
    static final String TAG = "VpnKey";
    static final String WS = "com.windscribe.vpn";
    /** Same as pressing the trigger key. */
    static final String ACT_TRIGGER = "com.ontop.vpnkey.TRIGGER";
    /** Always toggles, regardless of the trigger action setting. */
    static final String ACT_TOGGLE = "com.ontop.vpnkey.TOGGLE";
    static final String ACT_SHOW_IP = "com.ontop.vpnkey.SHOW_IP";
    /** How long the "press OK to toggle" card waits before giving OK/Back back to the app. */
    private static final long ASK_TIMEOUT_MS = 6000;
    /**
     * A confirm press this soon after the card appeared is a reflexive double-tap, not a decision:
     * the user cannot have read the card yet. Quick double-taps are ~150–250 ms apart.
     */
    private static final long ASK_REPRESS_GUARD_MS = 750;
    private static final boolean DEBUG_KEYS = false;

    private static final String ID_SWITCH = WS + ":id/vpn";
    private static final String ID_STATUS = WS + ":id/connection_status";
    private static final String ID_CITY = WS + ":id/city_name";
    private static final String ID_NODE = WS + ":id/node_name";

    private static final long FIND_SWITCH_TIMEOUT_MS = 8000;
    private static final long POLL_MS = 250;
    private static final long BACK_GAP_MS = 450;
    private static final int MAX_BACK_PRESSES = 5;
    private static final long TUNNEL_TIMEOUT_MS = 20000;
    private static final long IP_TIMEOUT_MS = 25000;
    private static final long IP_POLL_MS = 1500;

    static volatile VpnKeyService instance;

    /** True when the user has switched this service on in Accessibility settings (process-independent). */
    static boolean isEnabled(Context c) {
        AccessibilityManager am = c.getSystemService(AccessibilityManager.class);
        if (am == null) return false;
        String me = new ComponentName(c, VpnKeyService.class).flattenToShortString();
        for (AccessibilityServiceInfo i : am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (me.equals(i.getId())) return true;
        }
        return false;
    }

    private final Handler h = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private StatusCard card;
    private ConnectivityManager cm;
    private BroadcastReceiver rcv;
    private boolean busy;
    private String lastForegroundPkg;
    /** App the user was in when the toggle started; where we return if backing out of Windscribe fails. */
    private String returnPkg;
    /** "City (Node)" read off Windscribe's screen during the current toggle; null if unknown. */
    private String location;
    /** True while the status card is waiting for OK (toggle) or Back (leave it). */
    private boolean asking;
    private long askShownAt;
    /** The current card was opened by a Shield Menu-button launch, so Menu is its hotkey. */
    private boolean askFromMenu;
    /** After a Menu confirm, keep eating Menu this long so the second tap of a habitual double-tap goes nowhere. */
    private long menuSwallowUntil;
    private static final long MENU_SWALLOW_AFTER_CONFIRM_MS = 1000;
    /** Keys whose DOWN we swallowed while asking, so their UP is swallowed too (no orphan key-ups). */
    private final Set<Integer> swallowedDown = new HashSet<>();
    private final Runnable askTimeout = () -> { Log.i(TAG, "ask timed out"); dismissAsk(); };

    // ---- lifecycle ---------------------------------------------------------

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        prefs = new Prefs(this);
        card = new StatusCard(this, h);
        cm = getSystemService(ConnectivityManager.class);
        rcv = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (ACT_TRIGGER.equals(i.getAction())) onTrigger(true);
                else if (ACT_TOGGLE.equals(i.getAction())) toggle();
                else if (ACT_SHOW_IP.equals(i.getAction())) showIp();
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(ACT_TRIGGER);
        f.addAction(ACT_TOGGLE);
        f.addAction(ACT_SHOW_IP);
        registerReceiver(rcv, f);
        Log.i(TAG, "service connected, trigger key=" + prefs.triggerKey());
    }

    @Override public void onDestroy() {
        instance = null;
        if (rcv != null) try { unregisterReceiver(rcv); } catch (Throwable ignored) {}
        if (card != null) card.hide();
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        String pkg = e.getPackageName().toString();
        if (pkg.equals(WS) || pkg.equals(getPackageName()) || pkg.startsWith("com.android.systemui")) return;
        CharSequence cls = e.getClassName();
        if (cls != null && cls.toString().endsWith("Activity")) lastForegroundPkg = pkg;
    }

    @Override public void onInterrupt() {}

    // ---- key handling ------------------------------------------------------

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (DEBUG_KEYS) Log.i(TAG, "key " + e.getKeyCode() + " act=" + e.getAction() + " rep=" + e.getRepeatCount()
                + " held=" + (e.getEventTime() - e.getDownTime()) + "ms dev=" + e.getDeviceId());
        if (prefs.capturing()) return false;
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (!down && swallowedDown.remove(k)) return true; // UP of a key whose DOWN we ate
        int trigger = prefs.triggerKey();
        if (asking) {
            Boolean handled = onKeyWhileAsking(e, trigger);
            if (handled != null) return handled;
        } else if (down && k == KeyEvent.KEYCODE_MENU && SystemClock.uptimeMillis() < menuSwallowUntil) {
            swallowedDown.add(k); // trailing tap of a double-tap that already confirmed
            return true;
        }
        if (trigger == 0 || k != trigger) return false;
        if (down && e.getRepeatCount() == 0) onTrigger(false);
        return true; // swallow both DOWN and UP of the trigger key
    }

    /**
     * While the "press OK" card is up: OK or the hotkey again confirms (Menu counts as the hotkey
     * when the card came from a Menu-button launch), Back/Escape dismisses, Menu is otherwise left
     * alone, and any other key dismisses the card and goes through to the app. Returns null to
     * fall through to normal handling.
     */
    private Boolean onKeyWhileAsking(KeyEvent e, int trigger) {
        int k = e.getKeyCode();
        if (e.getAction() != KeyEvent.ACTION_DOWN) return null;
        boolean first = e.getRepeatCount() == 0;
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean menuHotkey = k == KeyEvent.KEYCODE_MENU && askFromMenu;
        if (ok || k == trigger || menuHotkey) {
            swallowedDown.add(k);
            if (first) confirmAsk(menuHotkey);
            return true;
        }
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
            swallowedDown.add(k);
            if (first) dismissAsk();
            return true;
        }
        if (k == KeyEvent.KEYCODE_MENU) return null; // the Shield may be mid double-tap; don't interfere
        dismissAsk();
        return null;
    }

    // ---- public entry points -----------------------------------------------

    /**
     * The trigger: toggle now, or show the state and ask, per setting. {@code fromLaunch} is true
     * when the Shield's Menu-button mapping launched the app rather than the hotkey being pressed.
     */
    void onTrigger(boolean fromLaunch) {
        if (busy) { Log.i(TAG, "trigger ignored: busy"); return; }
        if (asking) { confirmAsk(fromLaunch); return; }
        if (prefs.triggerAction() == Prefs.ACTION_ASK) askToToggle(fromLaunch);
        else toggle();
    }

    /** Status card with the current state, IP and (if known) location, waiting for OK or Back. */
    private void askToToggle(boolean fromMenu) {
        asking = true;
        askFromMenu = fromMenu;
        askShownAt = SystemClock.uptimeMillis();
        swallowedDown.clear();
        final boolean up = isVpnUp();
        final String prompt = !prefs.showHint() ? null : up ? "OK or hotkey to turn off" : "OK or hotkey to turn on";
        Log.i(TAG, "ask: vpn up=" + up);
        card.showState(up, "Checking IP…", prompt, prefs.cornerGravity());
        h.removeCallbacks(askTimeout);
        h.postDelayed(askTimeout, ASK_TIMEOUT_MS);
        IpLookup.fetch(h, ip -> {
            if (!asking) return;
            StringBuilder d = new StringBuilder(ip != null ? ip : "IP lookup failed");
            String loc = up ? prefs.locationFor(ip) : null;
            if (loc != null) d.append('\n').append(loc);
            card.updateState(up, d.toString(), prompt);
        });
    }

    /** OK or a second hotkey press: run the toggle, unless the press is just bounce from the first. */
    private void confirmAsk(boolean viaMenu) {
        if (!asking) return;
        if (SystemClock.uptimeMillis() - askShownAt < ASK_REPRESS_GUARD_MS) { Log.i(TAG, "ask: ignoring bounce"); return; }
        if (viaMenu) menuSwallowUntil = SystemClock.uptimeMillis() + MENU_SWALLOW_AFTER_CONFIRM_MS;
        dismissAsk();
        toggle();
    }

    private void dismissAsk() {
        if (!asking) return;
        asking = false;
        h.removeCallbacks(askTimeout);
        card.hide();
    }

    void toggle() {
        if (busy) { Log.i(TAG, "toggle ignored: busy"); return; }
        dismissAsk();
        busy = true;
        location = null;
        returnPkg = activePackage();
        if (returnPkg == null || WS.equals(returnPkg) || getPackageName().equals(returnPkg)) returnPkg = lastForegroundPkg;
        final boolean wasUp = isVpnUp();
        Log.i(TAG, "toggle start, vpn up=" + wasUp + " from=" + returnPkg);
        String msg = wasUp ? "Disconnecting VPN…" : "Connecting VPN…";
        int cover = prefs.coverMode();
        if (cover == Prefs.COVER_OFF) card.showCorner(msg, null, prefs.cornerGravity());
        else card.showCover(msg, null, cover == Prefs.COVER_BLACK);
        final String[] ipBefore = {null};
        IpLookup.fetch(h, ip -> ipBefore[0] = ip);

        // Launch only once the cover is on screen, so Windscribe's splash never shows through.
        card.whenDrawn(() -> {
            if (!launchWindscribe()) {
                finish(false, wasUp, ipBefore[0], "Windscribe is not installed");
                return;
            }
            waitForSwitchAndClick(wasUp, ipBefore);
        });
    }

    private void waitForSwitchAndClick(final boolean wasUp, final String[] ipBefore) {
        final long deadline = SystemClock.uptimeMillis() + FIND_SWITCH_TIMEOUT_MS;
        h.postDelayed(new Runnable() {
            @Override public void run() {
                AccessibilityNodeInfo sw = findInWindscribe(ID_SWITCH);
                if (sw != null) {
                    AccessibilityNodeInfo st = findInWindscribe(ID_STATUS);
                    location = readLocation();
                    Log.i(TAG, "switch found, status=" + (st != null ? st.getText() : "?") + " location=" + location);
                    boolean ok = sw.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    Log.i(TAG, "click -> " + ok);
                    h.postDelayed(() -> leaveWindscribe(0, () -> awaitTunnel(wasUp, ipBefore)), 600);
                } else if (SystemClock.uptimeMillis() < deadline) {
                    h.postDelayed(this, POLL_MS);
                } else {
                    Log.w(TAG, "switch not found");
                    leaveWindscribe(0, () -> finish(false, wasUp, ipBefore[0], "Couldn't find Windscribe's switch"));
                }
            }
        }, 400);
    }

    void showIp() {
        boolean up = isVpnUp();
        card.showState(up, "Checking IP…", null, prefs.cornerGravity());
        IpLookup.fetch(h, ip -> {
            String d = ip != null ? ip : "IP lookup failed";
            String loc = up ? prefs.locationFor(ip) : null;
            if (loc != null) d += "\n" + loc;
            card.updateState(up, d, null);
            card.hideAfter(prefs.cardSeconds() * 1000L);
        });
    }

    // ---- flow steps --------------------------------------------------------

    private boolean launchWindscribe() {
        Intent li = getPackageManager().getLeanbackLaunchIntentForPackage(WS);
        if (li == null) li = getPackageManager().getLaunchIntentForPackage(WS);
        if (li == null) return false;
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(li); return true; } catch (Throwable t) { Log.e(TAG, "launch failed", t); return false; }
    }

    /**
     * Back out of Windscribe one press at a time (it wants "back again to exit"), checking after
     * each press so no stray Back reaches the user's app. Falls back to relaunching the app the
     * user came from if Windscribe refuses to go.
     */
    private void leaveWindscribe(int pressed, Runnable then) {
        leaveWindscribe(pressed, 0, then);
    }

    private void leaveWindscribe(int pressed, int waits, Runnable then) {
        if (!windscribeWindowPresent()) {
            Log.i(TAG, "left Windscribe after " + pressed + " back press(es)");
            then.run();
            return;
        }
        if (pressed >= MAX_BACK_PRESSES) {
            Log.w(TAG, "still in Windscribe, relaunching " + returnPkg);
            relaunchPrevious();
            h.postDelayed(then, 800);
            return;
        }
        // Back goes to the active window. If Windscribe's window still exists but is no longer
        // active (exit transition in progress), pressing now would hit the user's app: wait instead.
        if (!WS.equals(activePackage())) {
            if (waits < 6) { h.postDelayed(() -> leaveWindscribe(pressed, waits + 1, then), 250); return; }
            Log.w(TAG, "Windscribe window lingering but inactive; relaunching " + returnPkg);
            relaunchPrevious();
            h.postDelayed(then, 800);
            return;
        }
        performGlobalAction(GLOBAL_ACTION_BACK);
        // Two presses is the normal exit; give a possible third much longer to prove itself needed.
        long gap = pressed + 1 < 2 ? BACK_GAP_MS : BACK_GAP_MS * 2;
        h.postDelayed(() -> leaveWindscribe(pressed + 1, 0, then), gap);
    }

    private void relaunchPrevious() {
        if (returnPkg == null) { performGlobalAction(GLOBAL_ACTION_HOME); return; }
        Intent li = getPackageManager().getLeanbackLaunchIntentForPackage(returnPkg);
        if (li == null) li = getPackageManager().getLaunchIntentForPackage(returnPkg);
        if (li == null) { performGlobalAction(GLOBAL_ACTION_HOME); return; }
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(li); } catch (Throwable t) { performGlobalAction(GLOBAL_ACTION_HOME); }
    }

    /** Wait for the VPN transport to appear/disappear, then for the public IP to actually change. */
    private void awaitTunnel(final boolean wasUp, final String[] ipBefore) {
        card.showCorner(wasUp ? "Disconnecting VPN…" : "Connecting VPN…", null, prefs.cornerGravity());
        final long deadline = SystemClock.uptimeMillis() + TUNNEL_TIMEOUT_MS;
        h.post(new Runnable() {
            @Override public void run() {
                boolean up = isVpnUp();
                if (up != wasUp) { awaitIpChange(wasUp, ipBefore[0]); return; }
                if (SystemClock.uptimeMillis() < deadline) { h.postDelayed(this, 500); return; }
                finish(false, wasUp, ipBefore[0], wasUp ? "VPN is still on" : "VPN did not turn on");
            }
        });
    }

    private void awaitIpChange(final boolean wasUp, final String ipBefore) {
        final long deadline = SystemClock.uptimeMillis() + IP_TIMEOUT_MS;
        final Runnable[] step = new Runnable[1];
        step[0] = () -> IpLookup.fetch(h, ip -> {
            boolean changed = ip != null && (ipBefore == null || !ip.equals(ipBefore));
            if (changed) { finish(true, wasUp, ip, null); return; }
            if (SystemClock.uptimeMillis() < deadline) { h.postDelayed(step[0], IP_POLL_MS); return; }
            finish(true, wasUp, ip != null ? ip : ipBefore, ip == null ? "IP lookup failed" : "IP unchanged");
        });
        step[0].run();
    }

    private void finish(boolean flipped, boolean wasUp, String ip, String note) {
        boolean upNow = flipped != wasUp;
        StringBuilder d = new StringBuilder();
        if (ip != null) d.append(ip);
        if (note != null) { if (d.length() > 0) d.append("  ·  "); d.append(note); }
        if (upNow && location != null) { if (d.length() > 0) d.append('\n'); d.append(location); }
        if (upNow && location != null && ip != null) prefs.rememberConnection(ip, location);
        else if (!upNow) prefs.forgetConnection();
        Log.i(TAG, "done: VPN " + (upNow ? "connected " : "disconnected ") + d);
        card.showState(upNow, d.toString(), null, prefs.cornerGravity());
        card.hideAfter(prefs.cardSeconds() * 1000L);
        busy = false;
    }

    // ---- helpers -----------------------------------------------------------

    boolean isVpnUp() {
        try {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Package owning the active (input-focused) window, or null. */
    private String activePackage() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        return root != null && root.getPackageName() != null ? root.getPackageName().toString() : null;
    }

    /** True while any Windscribe application window is on screen (dialogs and toasts included). */
    private boolean windscribeWindowPresent() {
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root != null && root.getPackageName() != null && WS.contentEquals(root.getPackageName())) return true;
        }
        return false;
    }

    /** Windscribe's selected location as shown on its main screen, e.g. "Cleveland (King James)". */
    private String readLocation() {
        String city = textOf(findInWindscribe(ID_CITY));
        String node = textOf(findInWindscribe(ID_NODE));
        if (city == null) return null;
        return node == null ? city : city + " (" + node + ")";
    }

    private static String textOf(AccessibilityNodeInfo n) {
        if (n == null || n.getText() == null) return null;
        String s = n.getText().toString().trim();
        return s.isEmpty() ? null : s;
    }

    private AccessibilityNodeInfo findInWindscribe(String viewId) {
        List<AccessibilityWindowInfo> wins = getWindows();
        for (AccessibilityWindowInfo w : wins) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null || root.getPackageName() == null || !WS.contentEquals(root.getPackageName())) continue;
            List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByViewId(viewId);
            if (hits != null && !hits.isEmpty()) return hits.get(0);
        }
        return null;
    }
}
