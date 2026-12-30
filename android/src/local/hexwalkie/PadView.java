package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import java.util.List;
import java.util.function.Consumer;

/** Sends every finger's place, in real millimetres, and leaves what it means to the PC. */
final class PadView extends View {
    private static final float UNITS_PER_MM = 40; // as in touchpad.py
    private static final int MAX_FINGERS = 5;
    private static final String[] HELP = {
            "1 finger", "move · tap to click · tap, then drag",
            "2 fingers", "scroll · tap for right click · pinch",
            "3 fingers", "← → slide windows · ↑ ↓ workspaces",
            "4 fingers", "↑ all workspaces · ↓ all windows"};

    private final Look look;
    private final Consumer<byte[]> out;
    private final float perPxX, perPxY;
    private final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG),
            head = new Paint(Paint.ANTI_ALIAS_FLAG), body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] xs = new float[MAX_FINGERS], ys = new float[MAX_FINGERS];
    private int fingers;
    private boolean enabled;

    PadView(Context c, Look look, Consumer<byte[]> out) {
        super(c);
        this.look = look;
        this.out = out;
        DisplayMetrics m = getResources().getDisplayMetrics();
        perPxX = 25.4f / m.xdpi * UNITS_PER_MM;
        perPxY = 25.4f / m.ydpi * UNITS_PER_MM;
        back.setColor(look.container);
        head.setColor(look.onSurface);
        head.setTypeface(Look.weight(700));
        head.setTextSize(look.dp(15));
        head.setTextAlign(Paint.Align.CENTER);
        body.setColor(look.dim);
        body.setTextSize(look.dp(14));
        body.setTextAlign(Paint.Align.CENTER);
        setContentDescription("Touchpad");
    }

    void connected(boolean on) { enabled = on; invalidate(); }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        setSystemGestureExclusionRects(List.of(new Rect(0, 0, r - l, b - t))); // no "back" from the edges here
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(InputDevice.SOURCE_TOUCHSCREEN); // less lag
        boolean none = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? e.getActionIndex() : -1;
        byte[] m = new byte[2 + 5 * MAX_FINGERS];
        int n = 0;
        for (int i = 0; !none && i < e.getPointerCount(); i++) {
            if (i == lifted || e.getPointerId(i) >= MAX_FINGERS) continue;
            xs[n] = e.getX(i);
            ys[n] = e.getY(i);
            int x = Math.max(0, Math.round(xs[n] * perPxX)), y = Math.max(0, Math.round(ys[n] * perPxY)), at = 2 + 5 * n++;
            m[at] = (byte) e.getPointerId(i);
            m[at + 1] = (byte) (x >> 8);
            m[at + 2] = (byte) x;
            m[at + 3] = (byte) (y >> 8);
            m[at + 4] = (byte) y;
        }
        fingers = n;
        m[0] = 'T';
        m[1] = (byte) n;
        out.accept(java.util.Arrays.copyOf(m, 2 + 5 * n));
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        float r = look.dp(32), cx = getWidth() / 2f;
        c.drawRoundRect(0, 0, getWidth(), getHeight(), r, r, back);
        if (!enabled) return;
        if (fingers == 0) {
            float step = look.dp(56), y = getHeight() / 2f - step * 1.5f;
            for (int i = 0; i < HELP.length; i += 2, y += step) {
                c.drawText(HELP[i], cx, y, head);
                c.drawText(HELP[i + 1], cx, y + look.dp(20), body);
            }
        }
        dot.setColor(fingers >= 3 ? look.tertiary : fingers == 2 ? look.secondaryBox : look.primary);
        for (int i = 0; i < fingers; i++) c.drawCircle(xs[i], ys[i], look.dp(30), dot);
    }
}
