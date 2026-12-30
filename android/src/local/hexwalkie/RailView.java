package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import java.util.function.Consumer;

/** Slide to scroll, flick to keep going. To the PC it is two fingers, so apps scroll as smoothly as with a touchpad. */
final class RailView extends View {
    private static final float GAIN = 1.7f, START_MM = 1.2f; // short thumb, long pages; below the start it would be a tap
    private final Look look;
    private final Consumer<byte[]> out;
    private final Finger finger;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float from, now;
    private boolean touching, scrolling;

    RailView(Context c, Look look, Consumer<byte[]> out) {
        super(c);
        this.look = look;
        this.out = out;
        finger = new Finger(c);
        setContentDescription("Scroll");
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        now = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                requestUnbufferedDispatch(InputDevice.SOURCE_TOUCHSCREEN);
                from = now;
                touching = true;
                scrolling = false;
                break;
            case MotionEvent.ACTION_MOVE:
                float mm = (now - from) * finger.mmY;
                if (!scrolling && Math.abs(mm) > START_MM) { scrolling = true; from = now; mm = 0; }
                if (scrolling) out.accept(Finger.together(2, 0, mm * GAIN));
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (scrolling) out.accept(Finger.lifted());
                touching = scrolling = false;
                break;
            default:
        }
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = w / 2;
        p.setColor(touching ? look.secondaryBox : look.high);
        c.drawRoundRect(0, 0, w, h, r, r, p);
        p.setColor(touching ? look.onSecondaryBox : look.dim);
        p.setStrokeWidth(look.dp(3));
        p.setStrokeCap(Paint.Cap.ROUND);
        float gap = look.dp(11), shift = touching ? (now - from) % gap : 0;
        for (int i = -2; i <= 2; i++) c.drawLine(w * 0.34f, h / 2 + i * gap + shift, w * 0.66f, h / 2 + i * gap + shift, p);
    }
}
