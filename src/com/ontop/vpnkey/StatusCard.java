package com.ontop.vpnkey;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

/**
 * The on-screen status card. Two modes:
 *  - cover: opaque full screen, hides Windscribe while we drive it.
 *  - corner: fixed-size rounded card in the user's chosen corner for progress / state.
 *
 * Corner layout (everything centred):
 *   [power glyph]  VPN is on        <- title centred on its own; glyph hangs to its left
 *                  198.44.141.75    <- grey
 *             Kansas City (Barbecue) <- white
 *          OK to turn off            <- small, pinned to the bottom
 */
final class StatusCard {
    static final int GREEN = 0xFF6FD08C, RED = 0xFFF07070;
    private static final int CARD_W_DP = 240, CARD_H_DP = 112;

    private final Context ctx;
    private final Handler h;
    private final WindowManager wm;
    private final FrameLayout root;
    private final LinearLayout box;
    private final RelativeLayout titleRow;
    private final PowerGlyph glyph;
    private final TextView title, body, hint;
    private final View spacer;
    private boolean shown, cover;
    private final Runnable hideRunnable = this::hide;

    StatusCard(Context ctx, Handler h) {
        this.ctx = ctx;
        this.h = h;
        wm = ctx.getSystemService(WindowManager.class);

        title = new TextView(ctx);
        title.setId(View.generateViewId());
        title.setTextColor(Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);

        glyph = new PowerGlyph(ctx);
        glyph.setVisibility(View.GONE);

        titleRow = new RelativeLayout(ctx);
        RelativeLayout.LayoutParams tp = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
        tp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        titleRow.addView(title, tp);
        // As tall as the title's line box, so the ring overshoots the letters a little top and bottom.
        RelativeLayout.LayoutParams gp = new RelativeLayout.LayoutParams(
                dp(20), RelativeLayout.LayoutParams.WRAP_CONTENT);
        gp.addRule(RelativeLayout.START_OF, title.getId());
        gp.addRule(RelativeLayout.ALIGN_TOP, title.getId());
        gp.addRule(RelativeLayout.ALIGN_BOTTOM, title.getId());
        gp.setMarginEnd(dp(16));
        titleRow.addView(glyph, gp);

        body = new TextView(ctx);
        body.setTextColor(0xFFC8C8C8);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(0, dp(6), 0, 0);

        spacer = new View(ctx);

        hint = new TextView(ctx);
        hint.setTextColor(0xFFB4B4B4);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);

        box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(10), dp(7), dp(10), dp(7));
        box.addView(titleRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(spacer, new LinearLayout.LayoutParams(0, 0, 1f)); // pushes the hint to the bottom
        box.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        root = new FrameLayout(ctx);
        root.addView(box);
    }

    // ---- public API ----------------------------------------------------------

    /** Full-screen cover with a centered message; {@code opaque} false gives a translucent dim instead. */
    void showCover(String t, String d, boolean opaque) {
        cover = true;
        set(t, null, d, null);
        root.setBackgroundColor(opaque ? 0xFF000000 : 0xCC000000);
        box.setBackground(null);
        box.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        attach(true);
    }

    /** Plain corner card (progress messages): title only, or title plus body text, no glyph. */
    void showCorner(String t, String d, int gravity) {
        showCorner(t, null, d, null, gravity);
    }

    /**
     * State card: "VPN is on/off" with the power glyph coloured by {@code up}, an optional body
     * ("ip" or "ip\nlocation" – the location line is drawn white) and an optional bottom hint.
     */
    void showState(boolean up, String body, String hintText, int gravity) {
        showCorner("VPN is " + (up ? "on" : "off"), up, body, hintText, gravity);
    }

    void updateState(boolean up, String body, String hintText) {
        if (!shown) return;
        // The corner card is a fixed size, so the text can change in place. Removing and
        // re-adding the overlay is what made the status card blink when the IP arrived.
        set("VPN is " + (up ? "on" : "off"), up, body, hintText);
    }

    void hideAfter(long ms) {
        h.removeCallbacks(hideRunnable);
        h.postDelayed(hideRunnable, ms);
    }

    void hide() {
        h.removeCallbacks(hideRunnable);
        if (!shown) return;
        try { wm.removeView(root); } catch (Throwable ignored) {}
        shown = false;
    }

    boolean isShown() { return shown; }

    boolean isCover() { return shown && cover; }

    /** Runs {@code r} once the card has actually been drawn (or immediately if it is not showing). */
    void whenDrawn(Runnable r) {
        if (!shown) { r.run(); return; }
        final boolean[] done = {false};
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                if (!done[0]) { done[0] = true; h.postDelayed(r, 60); } // let the frame reach the screen
                return true;
            }
        });
        h.postDelayed(() -> { if (!done[0]) { done[0] = true; r.run(); } }, 400); // safety net
    }

    // ---- internals -----------------------------------------------------------

    private void showCorner(String t, Boolean state, String body, String hintText, int gravity) {
        boolean alreadyCorner = shown && !cover;
        cover = false;
        set(t, state, body, hintText);
        root.setBackgroundColor(Color.TRANSPARENT);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6202020);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x40FFFFFF);
        box.setBackground(bg);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(CARD_W_DP), dp(CARD_H_DP), gravity);
        int m = dp(40);
        lp.setMargins(m, m, m, m);
        box.setLayoutParams(lp);
        if (!alreadyCorner) attach(false);
    }

    /** {@code state} null hides the glyph; body's first line goes grey, any second line white. */
    private void set(String t, Boolean state, String bodyText, String hintText) {
        h.removeCallbacks(hideRunnable);
        title.setText(t);
        glyph.setVisibility(state == null ? View.GONE : View.VISIBLE);
        if (state != null) glyph.setColor(state ? GREEN : RED);

        if (bodyText == null || bodyText.isEmpty()) {
            body.setText("");
            body.setVisibility(View.GONE);
        } else {
            // One text block keeps the lines tight; only the location (second line) turns white.
            SpannableString s = new SpannableString(bodyText);
            int nl = bodyText.indexOf('\n');
            if (nl >= 0) s.setSpan(new ForegroundColorSpan(Color.WHITE), nl + 1, s.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            body.setText(s);
            body.setVisibility(View.VISIBLE);
        }

        boolean hasHint = hintText != null && !hintText.isEmpty();
        hint.setText(hasHint ? hintText : "");
        hint.setVisibility(hasHint ? View.VISIBLE : View.GONE);
        spacer.setVisibility(hasHint ? View.VISIBLE : View.GONE); // no hint: content centres vertically
    }

    private void attach(boolean fullScreen) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                fullScreen ? WindowManager.LayoutParams.MATCH_PARENT : WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = fullScreen ? Gravity.FILL : ((FrameLayout.LayoutParams) box.getLayoutParams()).gravity;
        if (!fullScreen) lp.width = WindowManager.LayoutParams.WRAP_CONTENT;
        // Overlay windows do not reliably re-measure when their content changes, so a card that
        // changes content is removed and re-added rather than updated in place.
        if (shown) {
            try { wm.removeView(root); } catch (Throwable ignored) {}
            shown = false;
        }
        try {
            wm.addView(root, lp);
            shown = true;
        } catch (Throwable t) {
            shown = false;
        }
    }

    private int dp(int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** The ⏻ symbol: an open ring with a bar through the gap at the top, drawn as strokes. */
    static final class PowerGlyph extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        PowerGlyph(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(GREEN);
        }

        void setColor(int color) { p.setColor(color); invalidate(); }

        @Override protected void onDraw(Canvas canvas) {
            float size = Math.min(getWidth(), getHeight());
            float stroke = size * 0.12f;
            p.setStrokeWidth(stroke);
            // Centre on the capitals: bold caps at this size sit almost exactly at the line-box centre.
            float cx = getWidth() / 2f, cy = getHeight() / 2f - getHeight() * 0.01f;
            float rad = size / 2f - stroke * 0.6f;
            r.set(cx - rad, cy - rad, cx + rad, cy + rad);
            canvas.drawArc(r, -55, 290, false, p);               // ring with a gap at the top
            canvas.drawLine(cx, cy - rad - stroke * 0.3f, cx, cy, p); // bar through the gap
        }
    }
}
