package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Bundle;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.function.IntConsumer;

/** A thick slider from -100 to 100 with its name and value inside. The default is in the middle: marked, felt, and easy to hit. */
final class Dial extends View {
    private static final int SNAP = 5;
    private final Look look;
    private final String name;
    private final IntConsumer changed;
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path round = new Path();
    private int value;

    Dial(Context c, Look look, String name, int value, IntConsumer changed) {
        super(c);
        this.look = look;
        this.name = name;
        this.changed = changed;
        text.setTextSize(look.dp(15));
        text.setTypeface(Look.weight(600));
        setContentDescription(name);
        show(value);
    }

    /** What a position means: twice as fast at the end, half at the start. */
    static float scale(int value) { return (float) Math.pow(2, value / 100f); }

    void set(int v) {
        v = Math.max(-100, Math.min(100, v));
        if (Math.abs(v) <= SNAP) v = 0;
        if (v == value) return;
        if (v == 0) performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        show(v);
        changed.accept(v);
    }
    private void show(int v) { value = v; setStateDescription(said()); invalidate(); }
    private String said() { return value == 0 ? "Default" : String.format(java.util.Locale.ROOT, "%.2f×", scale(value)); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        float in = look.dp(20);
        if (e.getActionMasked() != MotionEvent.ACTION_CANCEL) set(Math.round((e.getX() - in) / (getWidth() - 2 * in) * 200 - 100));
        return true;
    }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
        super.onInitializeAccessibilityNodeInfo(n);
        n.setClassName("android.widget.SeekBar");
        n.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        n.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }
    @Override public boolean performAccessibilityAction(int action, Bundle b) {
        if (action != AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && action != AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return super.performAccessibilityAction(action, b);
        set(value + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 10 : -10));
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), in = look.dp(20), at = in + (w - 2 * in) * (value + 100) / 200f;
        round.rewind();
        round.addRoundRect(0, 0, w, h, look.dp(20), look.dp(20), Path.Direction.CW);
        c.save();
        c.clipPath(round);
        side(c, 0, at, look.primaryBox, look.onPrimaryBox);
        side(c, at, w, look.high, look.onSurface);
        box.setColor(look.primary);
        c.drawRect(at - look.dp(2), 0, at + look.dp(2), h, box);
        c.restore();
    }
    private void side(Canvas c, float from, float to, int back, int ink) {
        float w = getWidth(), h = getHeight(), line = h / 2 - (text.ascent() + text.descent()) / 2;
        c.save();
        c.clipRect(from, 0, to, h);
        c.drawColor(back);
        text.setColor(ink);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(name, look.dp(18), line, text);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText(said(), w - look.dp(18), line, text);
        box.setColor(ink);
        c.drawCircle(w / 2, h - look.dp(7), look.dp(2), box); // the default
        c.restore();
    }
}
