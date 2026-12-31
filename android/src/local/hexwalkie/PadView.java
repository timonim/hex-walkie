package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/** One thumb moves the pointer and clicks. With more fingers it sends their places and leaves what they mean to the PC. */
final class PadView extends View {
    interface Host extends Pie.Host {
        void touches(byte[] frame);
        void tapped();
        /** Volume Up is down: the thumb counts as three fingers. */
        boolean chord();
        void chordUsed();
    }

    private static final int MAX_FINGERS = 5, HOLD_MS = 420, AFTER_TAP_MS = 350, TAP_MS = 220;
    private static final float STILL_MM = 1.2f;

    private Host host;
    private final Finger finger;
    private final Look look;
    private final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] ids = new int[MAX_FINGERS];
    private final float[] xs = new float[MAX_FINGERS], ys = new float[MAX_FINGERS], px = new float[MAX_FINGERS], py = new float[MAX_FINGERS];
    private int fingers;
    private float downX, downY, screenX, screenY;
    private long downAt, tapAt;
    private boolean still, single, chord, spent, pie, again; // again: the button was still down from the tap before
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
        pie = host.pieOpen(this, screenX, screenY);
        invalidate();
    };

    // ---- the pointer, for one thumb ----

    final Motion motion = new Motion();
    private float lastX, lastY, owedX, owedY; // in mm; and pixels too small to send yet
    private long lastAt, stepAt;
    private boolean coasting, caught; // caught: this touch stopped a throw, so it isn't a click

    private void point(float dx, float dy) {
        owedX += dx * 8;
        owedY += dy * 8;
        int x = clamp(owedX), y = clamp(owedY);
        if (x == 0 && y == 0) return;
        owedX -= x;
        owedY -= y;
        host.touches(new byte[] {'M', (byte) (x >> 8), (byte) x, (byte) (y >> 8), (byte) y});
    }
    private static int clamp(float v) { return Math.round(Finger.clamp(v, -32000, 32000)); }

    private final Runnable coast = this::coast;
    private void coast() {
        long now = SystemClock.uptimeMillis();
        float[] d = coasting ? motion.coast(Math.min(40, now - stepAt)) : null;
        stepAt = now;
        if (d == null) { coasting = false; return; }
        point(d[0], d[1]);
        postOnAnimation(coast);
    }

    // The button goes down with a tap and up a moment later, so touching again in between can turn it into a drag.
    private static final int CLICK_MS = 170, DRAG_LIFT_MS = 400;
    private boolean button, dragging;
    private final Runnable release = () -> button(false);
    private void button(boolean down) {
        removeCallbacks(release);
        if (!down) dragging = false;
        if (button == down) return;
        button = down;
        host.touches(new byte[] {'B', (byte) (down ? 1 : 0)});
        invalidate();
    }
    /** The connection ended: the PC has let go by itself. */
    void forget() { removeCallbacks(release); button = dragging = coasting = false; stopGlide(); }

    // ---- at the end of the thumb's reach the pointer keeps going ----

    private static final int REST_MS = 90;
    private static final float WAY_MM = 1.2f;
    private float restX, restY, wayX, wayY;
    private long restAt, glideAt;
    private boolean gliding;
    private final Runnable glide = this::glide;

    private boolean atTheEnd() {
        float r = fan.r(px[0], py[0]), edge = look.dp(12);
        return r > Math.min(r1 - look.dp(2), fan.reach + look.dp(30)) || r < r0 - look.dp(24) || px[0] < edge || px[0] > getWidth() - edge || py[0] > getHeight() - edge;
    }
    /** Follows which way the thumb is going, and starts the glide once it rests at the end of its reach. */
    private void track(long now) {
        float x = px[0] * finger.mmX, y = py[0] * finger.mmY, dx = x - restX, dy = y - restY;
        if (Math.hypot(dx, dy) > WAY_MM) {
            if (gliding && dx * wayX + dy * wayY < 0) { stopGlide(); wayX = wayY = 0; } // pulled back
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
        long now = SystemClock.uptimeMillis();
        if (!gliding) { gliding = true; glideAt = stepAt = now; host.feel(WindowBar.TICK); }
        float step = motion.glide(now - glideAt) * Math.min(40, now - stepAt) / 1000f;
        stepAt = now;
        point((float) (wayX / way * step), (float) (wayY / way * step));
        postOnAnimation(glide);
    }
    private void one(MotionEvent e) {
        long now = e.getEventTime();
        float x = px[0] * finger.mmX, y = py[0] * finger.mmY;
        if (!still && !gliding && (x != lastX || y != lastY)) {
            float[] d = motion.move(x - lastX, y - lastY, now - lastAt);
            point(d[0], d[1]);
        }
        if (x != lastX || y != lastY) lastAt = now;
        lastX = x;
        lastY = y;
        if (!still) track(now);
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
            caught = coasting;
            coasting = false;
            motion.start();
            if (button && !chord) { removeCallbacks(release); again = true; } else again = false;
            wayX = wayY = owedX = owedY = 0;
            lastX = downX * finger.mmX;
            lastY = downY * finger.mmY;
            lastAt = downAt;
            restX = downX * finger.mmX;
            restY = downY * finger.mmY;
            restAt = downAt;
            removeCallbacks(held);
            // Right after a tap, holding means the start of a drag.
            if (!chord && !again && !caught && downAt - tapAt > AFTER_TAP_MS) postDelayed(held, HOLD_MS);
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) { single = false; button(false); stopGlide(); }
        boolean none = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        float dx = (e.getX() - downX) * finger.mmX, dy = (e.getY() - downY) * finger.mmY;
        if (e.getPointerCount() == 1 && Math.hypot(dx, dy) > STILL_MM && still) {
            still = false;
            lastX = e.getX() * finger.mmX; // without a jump
            lastY = e.getY() * finger.mmY;
            lastAt = e.getEventTime();
            if (again) { dragging = true; host.feel(WindowBar.TICK); }
        }
        if (none) {
            removeCallbacks(held);
            boolean tap = action == MotionEvent.ACTION_UP && single && still && !spent && !chord && e.getEventTime() - downAt < TAP_MS;
            if (tap && !caught) {
                boolean ends = dragging;
                button(false);
                if (!ends) { button(true); postDelayed(release, CLICK_MS); } // a second one makes a double click
                tapAt = e.getEventTime();
                host.tapped();
            } else if (button) {
                if (action == MotionEvent.ACTION_CANCEL) button(false);
                else postDelayed(release, dragging ? DRAG_LIFT_MS : 1); // time to put the thumb back and drag on
            } else if (action == MotionEvent.ACTION_UP && single && !still && !spent && !chord && !gliding
                    && motion.thrown(e.getEventTime() - lastAt)) {
                coasting = true;
                stepAt = SystemClock.uptimeMillis();
                postOnAnimation(coast);
            }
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
        if (single) {
            if (n == 1) one(e);
            else stopGlide();
        } else host.touches(Finger.frame(n, ids, xs, ys));
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        if (fan != null) fan.draw(c, back, r0, r1, a0, a1, look.dp(24));
        dot.setColor(dragging || chord || fingers >= 3 ? look.tertiary : fingers == 2 ? look.secondaryBox : look.primary);
        for (int i = 0; i < fingers; i++) c.drawCircle(px[i], py[i], look.dp(28), dot);
    }
}
