package local.hexwalkie;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/** Material 3 Expressive pieces: the phone's own colours, bouncy motion, buttons whose shape reacts. */
final class Look {
    /** Expressive "spatial" motion, which overshoots a little. */
    static final PathInterpolator BOUNCE = new PathInterpolator(0.42f, 1.67f, 0.21f, 0.90f);
    static final int BOUNCE_MS = 350;

    final int surface, onSurface, dim, container, pad, high, primary, onPrimary, primaryBox, onPrimaryBox,
            secondaryBox, onSecondaryBox, tertiary, onTertiary, tertiaryBox, onTertiaryBox, errorBox, onErrorBox;
    private final Context c;
    private final boolean night;

    Look(Context c) {
        this.c = c;
        night = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        surface = pick(android.R.color.system_surface_light, android.R.color.system_surface_dark);
        onSurface = pick(android.R.color.system_on_surface_light, android.R.color.system_on_surface_dark);
        dim = pick(android.R.color.system_on_surface_variant_light, android.R.color.system_on_surface_variant_dark);
        container = pick(android.R.color.system_surface_container_low_light, android.R.color.system_surface_container_low_dark);
        pad = pick(android.R.color.system_surface_container_light, android.R.color.system_surface_container_dark);
        high = pick(android.R.color.system_surface_container_highest_light, android.R.color.system_surface_container_highest_dark);
        primary = pick(android.R.color.system_primary_light, android.R.color.system_primary_dark);
        onPrimary = pick(android.R.color.system_on_primary_light, android.R.color.system_on_primary_dark);
        primaryBox = pick(android.R.color.system_primary_container_light, android.R.color.system_primary_container_dark);
        onPrimaryBox = pick(android.R.color.system_on_primary_container_light, android.R.color.system_on_primary_container_dark);
        secondaryBox = pick(android.R.color.system_secondary_container_light, android.R.color.system_secondary_container_dark);
        onSecondaryBox = pick(android.R.color.system_on_secondary_container_light, android.R.color.system_on_secondary_container_dark);
        tertiary = pick(android.R.color.system_tertiary_light, android.R.color.system_tertiary_dark);
        onTertiary = pick(android.R.color.system_on_tertiary_light, android.R.color.system_on_tertiary_dark);
        tertiaryBox = pick(android.R.color.system_tertiary_container_light, android.R.color.system_tertiary_container_dark);
        onTertiaryBox = pick(android.R.color.system_on_tertiary_container_light, android.R.color.system_on_tertiary_container_dark);
        errorBox = pick(android.R.color.system_error_container_light, android.R.color.system_error_container_dark);
        onErrorBox = pick(android.R.color.system_on_error_container_light, android.R.color.system_on_error_container_dark);
    }

    private int pick(int light, int dark) { return c.getColor(night ? dark : light); }
    boolean night() { return night; }
    float dp(float v) { return v * c.getResources().getDisplayMetrics().density; }
    static Typeface weight(int w) { return Typeface.create(Typeface.DEFAULT, w, false); }

    TextView label(int sp, int weight, int color) {
        TextView t = new TextView(c);
        t.setTextSize(sp);
        t.setTypeface(weight(weight));
        t.setTextColor(color);
        return t;
    }

    /** A button that squares off while pressed, and is round while selected. */
    final class Button extends TextView {
        private final GradientDrawable bg = new GradientDrawable();
        private float left, right; // resting corner radii: the inner corners of a connected group are small
        private float radiusL, radiusR;
        private boolean round;
        private ValueAnimator anim;

        Button(String s, int sp) {
            super(c);
            setText(s);
            setTextSize(sp);
            setTypeface(weight(600));
            setGravity(Gravity.CENTER);
            setPadding((int) dp(8), 0, (int) dp(8), 0);
            setMaxLines(1);
            setBackground(bg);
            setClickable(true);
            corners(28, 28);
        }

        Button corners(float l, float r) { left = dp(l); right = dp(r); radiusL = left; radiusR = right; apply(); return this; }
        Button colors(int back, int text) { bg.setColor(back); setTextColor(text); return this; }
        Button selected(boolean on) { if (round != on) { round = on; settle(); } setSelected(on); return this; }
        Button tap(Runnable r) {
            setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CONFIRM); r.run(); });
            return this;
        }

        private void apply() {
            float l = Math.max(0, radiusL), r = Math.max(0, radiusR);
            bg.setCornerRadii(new float[] {l, l, r, r, r, r, l, l});
        }
        private void settle() {
            float full = getHeight() > 0 ? getHeight() / 2f : dp(28);
            morph(isPressed() ? dp(10) : round ? full : left, isPressed() ? dp(10) : round ? full : right);
        }
        private void morph(float l, float r) {
            if (anim != null) anim.cancel();
            float l0 = radiusL, r0 = radiusR;
            anim = ValueAnimator.ofFloat(0, 1).setDuration(BOUNCE_MS);
            anim.setInterpolator(BOUNCE);
            anim.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                radiusL = l0 + (l - l0) * t;
                radiusR = r0 + (r - r0) * t;
                apply();
            });
            anim.start();
        }
        @Override public void setPressed(boolean p) {
            boolean was = isPressed();
            super.setPressed(p);
            if (was != p && bg != null) settle();
        }
    }

    interface Hold { void down(); void up(); }

    /** Acts on touch and release rather than on click. */
    static void hold(android.view.View v, Hold h) {
        v.setOnTouchListener((view, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { view.setPressed(true); h.down(); }
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) { view.setPressed(false); h.up(); }
            return true;
        });
    }
}
