package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/** Sends every finger's place and leaves what it means to the PC, apart from what one thumb needs. */
final class PadView extends View {
    interface Host {
        void touches(byte[] frame);
        void rightClick();
        void tapped();
        /** Volume Up is down: the thumb counts as three fingers. */
        boolean chord();
        void chordUsed();
    }

    private static final int MAX_FINGERS = 5, HOLD_MS = 480, AFTER_TAP_MS = 350;
    private static final float STILL_MM = 1.5f;
    private static final String[] HELP = {"Tap to click · hold still for right click", "Tap, then hold and move to drag", "Volume Up + slide to move the windows"};

    private Host host;
    private final Finger finger;
    private final Look look;
    private final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] ids = new int[MAX_FINGERS];
    private final float[] xs = new float[MAX_FINGERS], ys = new float[MAX_FINGERS], px = new float[MAX_FINGERS], py = new float[MAX_FINGERS];
    private int fingers;
    private float downX, downY;
    private long downAt, tapAt;
    private boolean still, single, chord, spent;
    boolean enabled, help;
    private final Runnable held = () -> {
        if (!still || !single || chord || spent) return;
        spent = true; // the rest of this touch means nothing
        fingers = 0;
        host.touches(Finger.lifted());
        host.rightClick();
        invalidate();
    };

    PadView(Context c, Look look, Host host) {
        super(c);
        this.look = look;
        this.host = host;
        finger = new Finger(c);
        back.setColor(look.container);
        text.setColor(look.dim);
        text.setTextSize(look.dp(13));
        text.setTextAlign(Paint.Align.CENTER);
        setContentDescription("Touchpad");
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            requestUnbufferedDispatch(InputDevice.SOURCE_TOUCHSCREEN); // less lag
            downX = e.getX();
            downY = e.getY();
            downAt = e.getEventTime();
            still = single = true;
            spent = false;
            chord = host.chord();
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
        host.touches(Finger.frame(n, ids, xs, ys));
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        float r = look.dp(32), cx = getWidth() / 2f;
        c.drawRoundRect(0, 0, getWidth(), getHeight(), r, r, back);
        if (help && enabled && fingers == 0)
            for (int i = 0; i < HELP.length; i++) c.drawText(HELP[i], cx, getHeight() / 2f + look.dp(24) * (i - 1), text);
        dot.setColor(chord || fingers >= 3 ? look.tertiary : fingers == 2 ? look.secondaryBox : look.primary);
        for (int i = 0; i < fingers; i++) c.drawCircle(px[i], py[i], look.dp(28), dot);
    }
}
