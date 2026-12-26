package com.ontop.vpnkey;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Invisible, non-touchable, FOCUSABLE overlay shown only while the ask card is up.
 * AccessibilityService.onKeyEvent only sees real hardware keys; injected keys
 * (adb shell input, ADB Remote, scrcpy) go to the focused window instead.
 */
final class KeyOverlay {
    interface Listener { boolean onKey(KeyEvent e); }

    private final Context ctx;
    private final Handler h;
    private final View view;
    private final Runnable hideRunnable = this::hideNow;
    private boolean shown;

    KeyOverlay(Context ctx, Handler h, Listener listener) {
        this.ctx = ctx;
        this.h = h;
        view = new View(ctx);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setOnKeyListener((v, keyCode, e) -> listener.onKey(e));
    }

    void show() {
        if (shown) return;
        WindowManager wm = ctx.getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSPARENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        try {
            wm.addView(view, lp);
            shown = true;
            view.requestFocus();
        } catch (Throwable ignored) {
            shown = false;
        }
    }

    /** Keep focus briefly so the UP of the key that closed the card is swallowed too. */
    void hideSoon() {
        if (!shown) return;
        h.removeCallbacks(hideRunnable);
        h.postDelayed(hideRunnable, 150);
    }

    void hideNow() {
        h.removeCallbacks(hideRunnable);
        if (!shown) return;
        WindowManager wm = ctx.getSystemService(WindowManager.class);
        try { wm.removeView(view); } catch (Throwable ignored) {}
        shown = false;
    }
}
