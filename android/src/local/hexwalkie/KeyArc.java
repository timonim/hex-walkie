package local.hexwalkie;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import java.util.List;

/** Keys on an arc around the thumb's joint, listed from the thumb's side outward. */
final class KeyArc extends View {
    /** What a key does with a touch at x, y. dx, dy: how far it slid, in dp. */
    interface Press {
        void down(float x, float y);
        default void move(float dx, float dy) {}
        void up(boolean cancelled);
    }

    static final class Key {
        String label;
        final float weight;
        final int code; // tells keys with the same label apart
        int style; // 0 plain, 1 main, 2 warning, 3 accent
        Press press;
        Key(String label, float weight, int code) { this.label = label; this.weight = weight; this.code = code; }
        Key style(int s) { style = s; return this; }
    }

    private final Look look;
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private Fan fan;
    float r0, r1;
    private float a0, a1, downX, downY;
    private List<Key> keys = List.of();
    private Key pressed, moving; // moving: the one last pressed, while it springs back
    private float depth;
    private ValueAnimator anim;
    private void sink(Key k, boolean down) {
        moving = k;
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(depth, down ? 1 : 0).setDuration(down ? 90 : Look.BOUNCE_MS);
        if (!down) anim.setInterpolator(Look.BOUNCE);
        anim.addUpdateListener(a -> { depth = (float) a.getAnimatedValue(); invalidate(); });
        anim.start();
    }

    KeyArc(Context c, Look look) {
        super(c);
        this.look = look;
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Look.weight(600));
    }

    void place(Fan f, float r0, float r1) {
        fan = f;
        this.r0 = r0;
        this.r1 = r1;
        float[] a = f.span(r0, r1);
        a0 = a[0];
        a1 = a[1];
        invalidate();
    }
    void set(List<Key> k) { keys = k; invalidate(); }

    private float total() { float t = 0; for (Key k : keys) t += k.weight; return t; }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            if (fan == null) return false;
            float r = fan.r(e.getX(), e.getY()), at = fan.angle(e.getX(), e.getY());
            if (r < r0 || r > r1 || at < a0 - 6 || at > a1 + 6) return false;
            at = (Finger.clamp(at, a0, a1 - 0.01f) - a0) / (a1 - a0) * total();
            pressed = null;
            for (Key k : keys) { if (at < k.weight) { pressed = k; break; } at -= k.weight; }
            if (pressed == null) return false;
            downX = e.getX();
            downY = e.getY();
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            depth = 0;
            sink(pressed, true);
            pressed.press.down(downX, downY);
        } else if (pressed != null && a == MotionEvent.ACTION_MOVE) {
            pressed.press.move((e.getX() - downX) / look.dp(1), (e.getY() - downY) / look.dp(1));
        } else if (pressed != null && (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)) {
            Key k = pressed;
            pressed = null;
            sink(k, false);
            k.press.up(a == MotionEvent.ACTION_CANCEL);
        }
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        if (fan == null || keys.isEmpty()) return;
        int[] back = {look.high, look.primary, look.errorBox, look.tertiaryBox}, ink = {look.onSurface, look.onPrimary, look.onErrorBox, look.onTertiaryBox};
        float each = (a1 - a0) / total(), at = a0, mid = (r0 + r1) / 2, gap = Fan.degrees(look.dp(1.5f), mid);
        for (Key k : keys) {
            float to = at + each * k.weight, sunk = k == moving ? depth : 0, in = look.dp(2.5f) * sunk;
            box.setColor(back[k.style]);
            fan.draw(c, box, r0 + in, r1 - in, at + gap, to - gap, look.dp(16 - 8 * Math.max(0, sunk)));
            float room = (float) Math.toRadians(to - at) * mid - look.dp(8);
            text.setColor(ink[k.style]);
            float fits = Math.max(room, r1 - r0 - look.dp(6));
            text.setTextSize(look.dp(16));
            boolean roomy = room > look.dp(130); // a long key, for a name
            if (!roomy && k.label.length() > 5 || text.measureText(k.label) > fits) text.setTextSize(look.dp(13));
            String s = TextUtils.ellipsize(k.label, text, fits, TextUtils.TruncateAt.END).toString();
            // Short words stay upright; long ones follow the arc.
            if (text.measureText(s) > look.dp(50) || roomy && s.length() > 1) fan.write(c, s, text, mid, at, to);
            else c.drawText(s, fan.x(mid, (at + to) / 2), fan.y(mid, (at + to) / 2) - (text.ascent() + text.descent()) / 2, text);
            at = to;
        }
    }
}
