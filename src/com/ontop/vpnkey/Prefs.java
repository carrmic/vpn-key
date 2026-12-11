package com.ontop.vpnkey;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.KeyEvent;

/** Thin wrapper over the app's SharedPreferences so the service and settings screen agree on keys/defaults. */
final class Prefs {
    private static final String FILE = "vpnkey";
    private static final String K_TRIGGER = "trigger_key";
    private static final String K_CAPTURING = "capturing";
    private static final String K_CORNER = "card_corner";
    private static final String K_SECONDS = "card_seconds";
    private static final String K_COVER = "cover_mode";
    private static final String K_ACTION = "trigger_action";
    private static final String K_HINT = "show_hint";
    private static final String K_LAST_IP = "last_vpn_ip";
    private static final String K_LAST_LOC = "last_vpn_location";

    static final int COVER_BLACK = 0, COVER_DIM = 1, COVER_OFF = 2;
    static final String[] COVER_NAMES = {"Black", "Dim", "Off"};

    static final int ACTION_TOGGLE = 0, ACTION_ASK = 1;
    static final String[] ACTION_NAMES = {"Toggle immediately", "Show status, OK to toggle"};

    static final int[] CARD_SECONDS = {3, 5, 8, 12};
    static final String[] CORNER_NAMES = {"Top left", "Top right", "Bottom left", "Bottom right"};
    private static final int[] CORNER_GRAVITY = {
            Gravity.TOP | Gravity.START, Gravity.TOP | Gravity.END,
            Gravity.BOTTOM | Gravity.START, Gravity.BOTTOM | Gravity.END};

    private final SharedPreferences sp;

    Prefs(Context c) { sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }

    /** 0 means "not set". */
    int triggerKey() { return sp.getInt(K_TRIGGER, 0); }
    void setTriggerKey(int code) { sp.edit().putInt(K_TRIGGER, code).apply(); }

    /**
     * Keys that may never become the trigger: the service would swallow them everywhere, which
     * would break navigating back to this screen to undo it (OK/Enter, Back/Escape, the D-pad),
     * or Android owns them outright (Home, Power).
     */
    static boolean isReservedKey(int k) {
        switch (k) {
            case KeyEvent.KEYCODE_HOME: case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            default:
                return false;
        }
    }

    static final String RESERVED_MSG = "OK, Back, the D-pad, Home and Power can't be the trigger key";

    String triggerKeyLabel() {
        int k = triggerKey();
        if (k == 0) return "Not set";
        String n = KeyEvent.keyCodeToString(k);
        if (n.startsWith("KEYCODE_")) n = n.substring(8);
        return n.replace('_', ' ') + "  (" + k + ")";
    }

    /** While true the service lets every key through so the settings screen can record one. */
    boolean capturing() { return sp.getBoolean(K_CAPTURING, false); }
    void setCapturing(boolean on) { sp.edit().putBoolean(K_CAPTURING, on).apply(); }

    int corner() { return sp.getInt(K_CORNER, 1); }
    void cycleCorner() { sp.edit().putInt(K_CORNER, (corner() + 1) % CORNER_NAMES.length).apply(); }
    int cornerGravity() { return CORNER_GRAVITY[corner()]; }

    /** What hides Windscribe while it is being switched: opaque black, a translucent dim, or nothing. */
    int coverMode() { return sp.getInt(K_COVER, COVER_BLACK); }
    void cycleCoverMode() { sp.edit().putInt(K_COVER, (coverMode() + 1) % COVER_NAMES.length).apply(); }

    /** What the trigger key does: flip the VPN at once, or show the current state and wait for OK. */
    int triggerAction() { return sp.getInt(K_ACTION, ACTION_TOGGLE); }
    void cycleTriggerAction() { sp.edit().putInt(K_ACTION, (triggerAction() + 1) % ACTION_NAMES.length).apply(); }

    /** Whether the "OK or hotkey to turn off" line is shown on the status card. */
    boolean showHint() { return sp.getBoolean(K_HINT, true); }
    void toggleShowHint() { sp.edit().putBoolean(K_HINT, !showHint()).apply(); }

    /**
     * Location is only readable off Windscribe's screen while we are switching it on, so remember
     * it together with the IP it produced; a status check can then show it as long as the IP still
     * matches, and says nothing about location otherwise.
     */
    void rememberConnection(String ip, String location) {
        sp.edit().putString(K_LAST_IP, ip).putString(K_LAST_LOC, location).apply();
    }
    void forgetConnection() { sp.edit().remove(K_LAST_IP).remove(K_LAST_LOC).apply(); }
    String locationFor(String ip) {
        String last = sp.getString(K_LAST_IP, null);
        return ip != null && ip.equals(last) ? sp.getString(K_LAST_LOC, null) : null;
    }

    int cardSeconds() { return sp.getInt(K_SECONDS, 5); }
    void cycleCardSeconds() {
        int cur = cardSeconds(), next = CARD_SECONDS[0];
        for (int i = 0; i < CARD_SECONDS.length; i++)
            if (CARD_SECONDS[i] == cur) { next = CARD_SECONDS[(i + 1) % CARD_SECONDS.length]; break; }
        sp.edit().putInt(K_SECONDS, next).apply();
    }
}
