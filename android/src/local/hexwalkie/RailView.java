package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import java.util.function.Consumer;

/** Slide to scroll, flick to keep going, circle to scroll without end, hold and slide to jump to the top or bottom. To the PC it is two fingers, so apps scroll as smoothly as with a touchpad. */
final class RailView extends View {
    private static final float GAIN = 1.7f, START_MM = 1.2f; // short thumb, long pages; below the start it would be a tap
    float scale = 1; // the scroll slider
    private final Look look;
    private Consumer<byte[]> out;
    private final Finger finger;
    private float lastX, lastY, heading, turned, at; // at: where the two fingers on the PC are, in mm
    private boolean headed, circling;
    private float flow, spin; // which way it scrolled when the circling began, and which way round that was

    private long landedAt;
    private final Runnable lift = () -> { landedAt = 0; out.accept(Finger.lifted()); };

    private void scrollBy(float mm) {
        if (Math.abs(at + mm) > 55) { out.accept(Finger.lifted()); at = 0; out.accept(Finger.together(2, 0, 0)); landedAt = SystemClock.uptimeMillis(); } // take a new grip
        at += mm;
        out.accept(Finger.together(2, 0, at));
    }
    private void follow(float x, float y) {
        float dx = x - lastX, dy = y - lastY, step = (float) Math.hypot(dx, dy);
        if (step < 0.7f) return;
        lastX = x;
        lastY = y;
        float now = (float) Math.toDegrees(Math.atan2(dy, dx)), turn = headed ? (float) Math.IEEEremainder(now - heading, 360) : 0;
        heading = now;
        headed = true;
        if (Math.abs(turn) > 100) turn = 0; // back the way it came, not round a corner
        turned = turned * turn < 0 ? turn : turned + turn;
        if (!circling && Math.abs(turned) > 200) {
            circling = true;
            spin = Math.signum(turned);
            if (flow == 0) flow = -1;
            host.feel(WindowBar.TICK);
        } else if (circling && turned * spin < -60) { spin = -spin; flow = -flow; } // now the other way round
        if (circling) scrollBy(flow * step * GAIN * scale);
        else { scrollBy(dy * GAIN * scale); if (Math.abs(turned) < 60 && Math.abs(dy) > 0.3f) flow = Math.signum(dy); }
    }
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Fan fan;
    private float r0, r1, a0, a1;
    void place(Fan f, float r0, float r1, float a0, float a1) { fan = f; this.r0 = r0; this.r1 = r1; this.a0 = a0; this.a1 = a1; invalidate(); }
    private boolean mine(MotionEvent e) {
        if (fan == null) return false;
        float r = fan.r(e.getX(), e.getY()), a = fan.angle(e.getX(), e.getY());
        return r >= r0 && r <= r1 && a >= a0 - 1 && a <= a1 + 6;
    }
    private float from, now, screenX, screenY;
    private boolean touching, scrolling, pie;
    private Pie.Host host;
    private final Runnable held = () -> { if (touching && !scrolling) pie = host.pieOpen(this, screenX, screenY); };

    RailView(Context c, Look look, Consumer<byte[]> out, Pie.Host host) {
        super(c);
        this.look = look;
        this.out = out;
        this.host = host;
        finger = new Finger(c);
        setContentDescription("Scroll");
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        now = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!mine(e)) return false;
                requestUnbufferedDispatch(InputDevice.SOURCE_TOUCHSCREEN);
                from = now;
                touching = true;
                if (landedAt != 0) { removeCallbacks(lift); lift.run(); }
                scrolling = pie = circling = headed = false;
                at = turned = flow = 0;
                screenX = e.getRawX();
                screenY = e.getRawY();
                removeCallbacks(held);
                postDelayed(held, 420);
                break;
            case MotionEvent.ACTION_MOVE:
                if (pie) { host.pieMove(e.getRawX(), e.getRawY()); break; }
                float mm = (now - from) * finger.mmY;
                if (!scrolling && Math.abs(mm) > START_MM) {
                    scrolling = true;
                    from = now;
                    lastX = e.getX() * finger.mmX;
                    lastY = now * finger.mmY;
                    out.accept(Finger.together(2, 0, 0));
                    landedAt = 0;
                    removeCallbacks(held);
                } else if (scrolling) follow(e.getX() * finger.mmX, now * finger.mmY);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(held);
                if (pie) { pie = false; host.pieEnd(e.getActionMasked() == MotionEvent.ACTION_UP); }
                long since = SystemClock.uptimeMillis() - landedAt;
                if (scrolling && since < 220) postDelayed(lift, 220 - since); // sooner, a new grip would count as a two-finger tap
                else if (scrolling) lift.run();
                touching = scrolling = false;
                break;
            default:
        }
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        if (fan == null) return;
        p.setColor(touching ? look.secondaryBox : look.high);
        fan.draw(c, p, r0, r1, a0, a1, look.dp(22));
        p.setColor(touching ? look.onSecondaryBox : look.dim);
        p.setStrokeWidth(look.dp(3));
        p.setStrokeCap(Paint.Cap.ROUND);
        float gap = look.dp(11), shift = touching ? (now - from) % gap : 0, mid = (r0 + r1) / 2, wide = (a1 - a0) * 0.16f, a = (a0 + a1) / 2;
        for (int i = -2; i <= 2; i++) {
            float r = mid + i * gap - shift;
            c.drawLine(fan.x(r, a - wide), fan.y(r, a - wide), fan.x(r, a + wide), fan.y(r, a + wide), p);
        }
    }
}
