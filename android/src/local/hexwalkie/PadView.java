package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/** Sends every finger's place and leaves what it means to the PC, apart from what one thumb needs. */
final class PadView extends View {
    interface Host extends Pie.Host {
        void touches(byte[] frame);
        void tapped();
        /** Volume Up is down: the thumb counts as three fingers. */
        boolean chord();
        void chordUsed();
    }

    private static final int MAX_FINGERS = 5, HOLD_MS = 420, AFTER_TAP_MS = 350;
    private static final float STILL_MM = 1.5f;

    private Host host;
    private final Finger finger;
    private final Look look;
    private final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] ids = new int[MAX_FINGERS];
    private final float[] xs = new float[MAX_FINGERS], ys = new float[MAX_FINGERS], px = new float[MAX_FINGERS], py = new float[MAX_FINGERS];
    private int fingers;
    private float downX, downY, screenX, screenY;
    private long downAt, tapAt;
    private boolean still, single, chord, spent, pie;
    private Fan fan;
    private float r0, r1, a0, a1;
    void place(Fan f, float r0, float r1, float a0, float a1) { fan = f; this.r0 = r0; this.r1 = r1; this.a0 = a0; this.a1 = a1; invalidate(); }
    private boolean mine(MotionEvent e) {
        if (fan == null) return false;
        float r = fan.r(e.getX(), e.getY()), a = fan.angle(e.getX(), e.getY());
        return r >= r0 && r <= r1 && a >= a0 - 1 && a <= a1 + 6;
    }
    private final Runnable held = () -> {
        if (!still || !single || chord || spent) return;
        spent = true; // the rest of this touch means nothing
        fingers = 0;
        host.touches(Finger.lifted());
        pie = host.pieOpen(this, screenX, screenY);
        invalidate();
    };

    // ---- at the end of the thumb's reach the pointer keeps going ----

    private static final int REST_MS = 250;
    private static final float WAY_MM = 1.2f, SLOW = 25, FAST = 110; // mm per second
    private float offX, offY; // how far the finger on the PC is from the real one, in mm
    private float restX, restY, wayX, wayY;
    private long restAt, glideAt, stepAt, landedAt;
    private boolean gliding;
    private final Runnable lift = () -> { landedAt = 0; host.touches(Finger.lifted()); };
    private final Runnable glide = this::glide;

    private boolean atTheEnd() {
        float r = fan.r(px[0], py[0]), edge = look.dp(12);
        return r > fan.reach - look.dp(23) || r < r0 - look.dp(56) || px[0] < edge || px[0] > getWidth() - edge || py[0] > getHeight() - edge;
    }
    /** Follows which way the thumb is going, and starts the glide once it rests at the end of its reach. */
    private void track(long now) {
        float x = px[0] * finger.mmX, y = py[0] * finger.mmY, dx = x - restX, dy = y - restY;
        if (Math.hypot(dx, dy) > WAY_MM) {
            if (gliding && dx * wayX + dy * wayY < 0) stopGlide(); // pulled back
            wayX = 0.6f * wayX + dx;
            wayY = 0.6f * wayY + dy;
            restX = x;
            restY = y;
            restAt = now;
        }
        if (!atTheEnd()) stopGlide();
        else if (!gliding) { removeCallbacks(glide); postDelayed(glide, Math.max(1, restAt + REST_MS - now)); }
    }
    private void stopGlide() { gliding = false; removeCallbacks(glide); }
    private void glide() {
        double way = Math.hypot(wayX, wayY);
        if (fingers != 1 || still || spent || chord || way < 0.5 || !atTheEnd()) { gliding = false; return; }
        long now = android.os.SystemClock.uptimeMillis();
        if (!gliding) { gliding = true; glideAt = stepAt = now; host.feel(WindowBar.TICK); }
        float speed = SLOW + (FAST - SLOW) * Math.min(1, (now - glideAt) / 1200f), step = speed * Math.min(40, now - stepAt) / 1000f;
        stepAt = now;
        offX += (float) (wayX / way * step);
        offY += (float) (wayY / way * step);
        sendOne();
        postOnAnimation(glide);
    }
    /** The PC's pad is 68 x 170 mm. At its edge the finger is put down again further back, which the pointer doesn't notice. */
    private void sendOne() {
        float x = px[0] * finger.mmX, y = py[0] * finger.mmY, vx = x + offX, vy = y + offY;
        if (gliding && (vx < 3 || vx > 65 || vy < 3 || vy > 165)) {
            host.touches(Finger.lifted());
            offX = 34 - x - Math.signum(wayX) * (Math.abs(wayX) > Math.abs(wayY) / 3 ? 22 : 0);
            offY = 85 - y - Math.signum(wayY) * (Math.abs(wayY) > Math.abs(wayX) / 3 ? 50 : 0);
            landedAt = android.os.SystemClock.uptimeMillis();
        }
        xs[0] = Finger.clamp(x + offX, 0, 67.9f);
        ys[0] = Finger.clamp(y + offY, 0, 169.9f);
        host.touches(Finger.frame(1, ids, xs, ys));
    }

    PadView(Context c, Look look, Host host) {
        super(c);
        this.look = look;
        this.host = host;
        finger = new Finger(c);
        back.setColor(look.pad);
        setContentDescription("Touchpad");
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!mine(e)) return false;
            requestUnbufferedDispatch(InputDevice.SOURCE_TOUCHSCREEN); // less lag
            downX = e.getX();
            downY = e.getY();
            screenX = e.getRawX();
            screenY = e.getRawY();
            downAt = e.getEventTime();
            pie = false;
            still = single = true;
            spent = false;
            chord = host.chord();
            stopGlide();
            if (landedAt != 0) { removeCallbacks(lift); lift.run(); }
            offX = offY = wayX = wayY = 0;
            restX = downX * finger.mmX;
            restY = downY * finger.mmY;
            restAt = downAt;
            removeCallbacks(held);
            // Right after a tap, holding means the start of a drag.
            if (!chord && downAt - tapAt > AFTER_TAP_MS) postDelayed(held, HOLD_MS);
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) single = false;
        boolean none = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        float dx = (e.getX() - downX) * finger.mmX, dy = (e.getY() - downY) * finger.mmY;
        if (e.getPointerCount() == 1 && Math.hypot(dx, dy) > STILL_MM) still = false;
        if (none) {
            removeCallbacks(held);
            if (!spent && still && e.getEventTime() - downAt < 200) { tapAt = e.getEventTime(); host.tapped(); }
        }
        if (pie) {
            if (action == MotionEvent.ACTION_MOVE) host.pieMove(e.getRawX(), e.getRawY());
            else { pie = false; host.pieEnd(action == MotionEvent.ACTION_UP); } // a second finger cancels
        }
        if (spent) return true;
        if (chord) {
            if (!still) host.chordUsed();
            fingers = none ? 0 : 1;
            px[0] = e.getX();
            py[0] = e.getY();
            if (none) host.touches(Finger.lifted());
            else if (!still) host.touches(Finger.together(3, dx, dy)); // a still touch would be a three-finger tap
            invalidate();
            return true;
        }
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? e.getActionIndex() : -1, n = 0;
        for (int i = 0; !none && i < e.getPointerCount(); i++) {
            if (i == lifted || e.getPointerId(i) >= MAX_FINGERS) continue;
            ids[n] = e.getPointerId(i);
            px[n] = e.getX(i);
            py[n] = e.getY(i);
            xs[n] = px[n] * finger.mmX;
            ys[n] = py[n] * finger.mmY;
            n++;
        }
        fingers = n;
        if (n == 1 && single) {
            track(e.getEventTime());
            sendOne();
        } else {
            stopGlide();
            long since = android.os.SystemClock.uptimeMillis() - landedAt;
            if (n == 0 && landedAt != 0 && since < 220) postDelayed(lift, 220 - since); // sooner, it would count as a tap
            else { landedAt = 0; host.touches(Finger.frame(n, ids, xs, ys)); }
        }
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        if (fan != null) fan.draw(c, back, r0, r1, a0, a1, look.dp(24));
        dot.setColor(chord || fingers >= 3 ? look.tertiary : fingers == 2 ? look.secondaryBox : look.primary);
        for (int i = 0; i < fingers; i++) c.drawCircle(px[i], py[i], look.dp(28), dot);
    }
}
