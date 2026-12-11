package com.ontop.vpnkey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.util.Log;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** D-pad friendly settings screen: service status, trigger key capture, card options, test buttons. */
public class MainActivity extends Activity {
    private Prefs prefs;
    private Row serviceRow, keyRow, actionRow, hintRow, coverRow, cornerRow, secondsRow;
    private boolean capturing;
    private final Handler h = new Handler(Looper.getMainLooper());
    /** Re-reads the service state while visible so the row flips to "Running" the moment it binds. */
    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); h.postDelayed(this, 1000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        if (launchedBySystem()) { toggleAndClose(); return; }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(56), dp(40), dp(56), dp(40));
        col.setBackgroundColor(0xFF101418);

        // Heading: [power glyph] VPN Key  for Windscribe  v1.x  – like the banner, title bold,
        // subtitle lighter and smaller, version smallest; all on one baseline.
        LinearLayout headingRow = new LinearLayout(this);
        headingRow.setOrientation(LinearLayout.HORIZONTAL);
        headingRow.setBaselineAligned(true);
        headingRow.setGravity(Gravity.CENTER_VERTICAL);
        StatusCard.PowerGlyph glyph = new StatusCard.PowerGlyph(this);
        glyph.setColor(Color.WHITE);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(30), dp(30));
        glp.setMarginEnd(dp(14));
        headingRow.addView(glyph, glp);
        TextView heading = new TextView(this);
        heading.setText("VPN Key");
        heading.setTextColor(Color.WHITE);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        headingRow.addView(heading);
        TextView sub2 = new TextView(this);
        sub2.setText("for Windscribe");
        sub2.setTextColor(0xFFA0A8B0);
        sub2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        sub2.setPadding(dp(10), 0, 0, 0);
        headingRow.addView(sub2);
        TextView version = new TextView(this);
        version.setText("v" + versionName());
        version.setTextColor(0xFF6C7680);
        version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        version.setPadding(dp(12), 0, 0, 0);
        headingRow.addView(version);
        col.addView(headingRow);

        TextView sub = new TextView(this);
        sub.setText("Press the trigger key in any app to flip Windscribe on or off. "
                + "Windscribe opens briefly while it is switched (covered, if you like), then you are "
                + "returned to your app and the new IP and location are shown once the IP changes.");
        sub.setTextColor(0xFFA0A8B0);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        sub.setPadding(0, dp(6), 0, dp(24));
        col.addView(sub);

        serviceRow = addRow(col, "Accessibility service", "", v -> openAccessibilitySettings());
        keyRow = addRow(col, "Trigger key", "", v -> chooseTriggerMethod());
        actionRow = addRow(col, "Trigger key action", "", v -> { prefs.cycleTriggerAction(); refresh(); });
        coverRow = addRow(col, "Cover screen while switching", "", v -> { prefs.cycleCoverMode(); refresh(); });
        cornerRow = addRow(col, "Status card position", "", v -> { prefs.cycleCorner(); refresh(); });
        hintRow = addRow(col, "Hint on status card", "", v -> { prefs.toggleShowHint(); refresh(); });
        secondsRow = addRow(col, "Status card stays for", "", v -> { prefs.cycleCardSeconds(); refresh(); });

        addSpacer(col);
        addRow(col, "Show current IP", "test the card", v -> send(VpnKeyService.ACT_SHOW_IP));
        addRow(col, "Toggle VPN now", "runs the full switch", v -> send(VpnKeyService.ACT_TOGGLE));

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF101418); // window itself is transparent (see SettingsTheme)
        sv.setFocusable(false);
        sv.setDescendantFocusability(ScrollView.FOCUS_AFTER_DESCENDANTS);
        sv.addView(col);
        setContentView(sv);
        serviceRow.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
        tick.run();
    }

    @Override protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
        if (capturing) endCapture();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (launchedBySystem()) { toggleAndClose(); return; }
        refresh();
    }

    /**
     * True when the system itself started us – i.e. the Shield's "Customize Menu button → Start any
     * apps" – rather than the home screen or Recents. The referrer names the calling package;
     * system_server launches report as "android" (or carry no referrer at all).
     */
    private boolean launchedBySystem() {
        Uri ref = getReferrer();
        String host = ref != null ? ref.getHost() : null;
        Log.i(VpnKeyService.TAG, "settings launched, referrer=" + ref);
        return "android".equals(host);
    }

    /** Menu-button launch: don't show settings, act like the trigger key and vanish. */
    private void toggleAndClose() {
        if (VpnKeyService.isEnabled(this)) sendBroadcast(new Intent(VpnKeyService.ACT_TRIGGER).setPackage(getPackageName()));
        else toast("VPN Key: accessibility service is not enabled");
        finish();
        overridePendingTransition(0, 0);
    }

    private void refresh() {
        boolean on = VpnKeyService.isEnabled(this);
        serviceRow.setValue(on ? "Running" : "Not enabled – select to turn on", on ? 0xFF6FD08C : 0xFFF0A050);
        keyRow.setValue(capturing ? "Press the key on your remote now…" : prefs.triggerKeyLabel(),
                capturing ? 0xFF6FB8FF : Color.WHITE);
        actionRow.setValue(Prefs.ACTION_NAMES[prefs.triggerAction()], Color.WHITE);
        hintRow.setValue(prefs.showHint() ? "On" : "Off", Color.WHITE);
        coverRow.setValue(Prefs.COVER_NAMES[prefs.coverMode()], Color.WHITE);
        cornerRow.setValue(Prefs.CORNER_NAMES[prefs.corner()], Color.WHITE);
        secondsRow.setValue(prefs.cardSeconds() + " seconds", Color.WHITE);
    }

    /**
     * Android TV builds (the Shield included) often route ACTION_ACCESSIBILITY_SETTINGS to a stub
     * that only shows "You don't have an app that can do this". Detect that and open the main
     * Settings app with directions instead.
     */
    private void openAccessibilitySettings() {
        Intent direct = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(direct, 0);
        boolean stub = ri == null || ri.activityInfo == null
                || ri.activityInfo.packageName.contains("stubs");
        if (!stub) { startActivity(direct); return; }
        Toast.makeText(this, "Settings → Device Preferences → Accessibility → VPN Key for Windscribe",
                Toast.LENGTH_LONG).show();
        try { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
        catch (Throwable t) { toast("Couldn't open Settings"); }
    }

    private void chooseTriggerMethod() {
        new AlertDialog.Builder(this)
                .setTitle("Set trigger key")
                .setItems(new CharSequence[]{"Press the key on the remote", "Type a keycode number", "Clear (no trigger key)"},
                        (d, which) -> {
                            if (which == 0) beginCapture();
                            else if (which == 1) promptKeycode();
                            else { prefs.setTriggerKey(0); refresh(); toast("Trigger key cleared"); }
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void beginCapture() {
        capturing = true;
        prefs.setCapturing(true);
        refresh();
    }

    private void endCapture() {
        capturing = false;
        prefs.setCapturing(false);
        refresh();
    }

    /** Lets the user type an Android keycode (e.g. 67 for DEL) instead of pressing the key. */
    private void promptKeycode() {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER);
        in.setHint("e.g. 67 = DEL, 92 = PAGE UP");
        if (prefs.triggerKey() != 0) in.setText(String.valueOf(prefs.triggerKey()));
        in.setSelectAllOnFocus(true);
        int pad = dp(20);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, dp(8), pad, 0);
        wrap.addView(in);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Trigger keycode")
                .setMessage("Android keycode number. OK, Back, D-pad, Home and Power cannot be used.")
                .setView(wrap)
                .setPositiveButton("Set", (d, w) -> applyKeycode(in.getText().toString()))
                .setNegativeButton("Cancel", null)
                .create();
        in.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { applyKeycode(in.getText().toString()); dlg.dismiss(); return true; }
            return false;
        });
        in.setImeOptions(EditorInfo.IME_ACTION_DONE);
        dlg.show();
    }

    private void applyKeycode(String s) {
        int k;
        try { k = Integer.parseInt(s.trim()); } catch (NumberFormatException e) { toast("Not a number"); return; }
        if (k <= 0 || k > KeyEvent.getMaxKeyCode()) { toast("Keycode must be 1–" + KeyEvent.getMaxKeyCode()); return; }
        if (Prefs.isReservedKey(k)) { toast(Prefs.RESERVED_MSG); return; }
        prefs.setTriggerKey(k);
        refresh();
        toast("Trigger key: " + prefs.triggerKeyLabel());
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Throwable t) { return "?"; }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (!capturing) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            int k = e.getKeyCode();
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) endCapture();
            else if (Prefs.isReservedKey(k)) toast(Prefs.RESERVED_MSG); // keep listening for another key
            else {
                prefs.setTriggerKey(k);
                endCapture();
            }
        }
        return true; // eat everything while capturing, including the UP
    }

    private void send(String action) {
        if (!VpnKeyService.isEnabled(this)) {
            serviceRow.requestFocus();
            refresh();
            return;
        }
        sendBroadcast(new Intent(action).setPackage(getPackageName()));
    }

    // ---- row widgets -------------------------------------------------------

    private Row addRow(LinearLayout parent, String title, String value, View.OnClickListener l) {
        Row r = new Row(title, value);
        r.setOnClickListener(l);
        parent.addView(r);
        return r;
    }

    private void addSpacer(LinearLayout parent) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(18)));
        parent.addView(v);
    }

    private final class Row extends LinearLayout {
        final TextView title, value;

        Row(String t, String v) {
            super(MainActivity.this);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(20), dp(14), dp(20), dp(14));
            setFocusable(true);
            setClickable(true);
            setBackground(rowBackground());
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            setLayoutParams(lp);

            title = new TextView(getContext());
            title.setText(t);
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
            title.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            addView(title);

            value = new TextView(getContext());
            value.setText(v);
            value.setTextColor(Color.WHITE);
            value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            value.setGravity(Gravity.END);
            addView(value);
        }

        void setValue(String v, int color) {
            value.setText(v);
            value.setTextColor(color);
        }
    }

    private StateListDrawable rowBackground() {
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0xFF2A3A4C);
        focused.setCornerRadius(dp(10));
        focused.setStroke(dp(2), 0xFF6FB8FF);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0xFF1A2026);
        normal.setCornerRadius(dp(10));
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, focused);
        s.addState(new int[]{}, normal);
        return s;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
