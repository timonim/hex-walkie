package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The PC's windows in their real order, on an arc at the thumb's reach. Sweep to walk through them, tap one to go there,
 * flick outward or inward for another workspace, hold to see everything or, by sliding on, to do something with that window.
 */
final class WindowBar extends View {
    static final int TICK = 0, END = 1, SPACE = 2, HOLD = 3;
    interface Host extends Pie.Host { void focus(String id); void workspace(int index); }

    private static final float STEP_MM = 8, START_MM = 3, FLICK_MM = 6;
    private static final int HOLD_MS = 420, SETTLE_MS = 900;
    private final Look look;
    private Host host;
    private final Finger finger;
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private boolean dotsRight; // the workspace dots sit away from the thumb
    private Fan fan;
    private float r0, r1, a0, a1, mid;
    void place(Fan f, float r0, float r1) {
        fan = f;
        this.r0 = r0;
        this.r1 = r1;
        mid = (r0 + r1) / 2;
        float[] a = f.span(r0, r1);
        a0 = a[0];
        a1 = a[1];
        dotsRight = !f.right;
        jump = true;
        invalidate();
    }
    /** From here on, x runs along the arc from left to right, in pixels at its middle. */
    private float length() { return (float) Math.toRadians(a1 - a0) * mid; }
    private float along(float angle) { return (float) Math.toRadians(fan.right ? a1 - angle : angle - a0) * mid; }
    private float angleAt(float x) { return fan.right ? a1 - Fan.degrees(x, mid) : a0 + Fan.degrees(x, mid); }
    private void piece(Canvas c, float from, float to, float corner) {
        fan.draw(c, box, r0, r1, Math.min(angleAt(from), angleAt(to)), Math.max(angleAt(from), angleAt(to)), corner);
    }
    private void write(Canvas c, String s, float from, float to) {
        fan.write(c, s, text, mid, Math.min(angleAt(from), angleAt(to)), Math.max(angleAt(from), angleAt(to)));
    }

    private JSONArray windows, spaces; // null while unknown
    private int shown = -1; // the highlighted window
    private String wanted; // asked for, not confirmed by the PC yet
    private long wantedAt, lastDraw;
    private float offset;
    private boolean jump = true;
    private float downX, downY, anchor, screenX, screenY;
    private boolean moved, scrubbing, done, bumped, pie;
    private final Runnable held = () -> { if (!moved && !done && windows != null) { done = true; pie = host.pieOpen(this, screenX, screenY); } };
    private final Runnable settle = () -> { wanted = null; sync(); };

    WindowBar(Context c, Look look, Host host) {
        super(c);
        this.look = look;
        this.host = host;
        finger = new Finger(c);
        text.setTextSize(look.dp(14));
        text.setTypeface(Look.weight(600));
        text.setTextAlign(Paint.Align.CENTER);
        setContentDescription("Windows");
    }

    void show(JSONObject strip) {
        JSONArray w = strip == null ? null : strip.optJSONArray("windows"), s = strip == null ? null : strip.optJSONArray("workspaces");
        if (w == null || s == null) { windows = spaces = null; wanted = null; shown = -1; jump = true; invalidate(); return; }
        if (windows == null) jump = true;
        windows = w;
        spaces = s;
        sync();
    }

    private void sync() {
        if (windows == null) return;
        int actual = -1, asked = -1;
        for (int i = 0; i < windows.length(); i++) {
            JSONObject o = windows.optJSONObject(i);
            if (o.optBoolean("focused")) actual = i;
            if (o.optString("id").equals(wanted)) asked = i;
        }
        // While walking quickly the PC's answers lag behind the thumb.
        if (wanted != null && (asked < 0 || asked == actual && !scrubbing || SystemClock.uptimeMillis() - wantedAt > SETTLE_MS)) wanted = null;
        shown = wanted != null ? asked : actual;
        invalidate();
    }

    private void go(int i) {
        wanted = windows.optJSONObject(i).optString("id");
        wantedAt = SystemClock.uptimeMillis();
        shown = i;
        removeCallbacks(settle);
        postDelayed(settle, SETTLE_MS);
        host.focus(wanted);
        host.feel(TICK);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (fan == null) return false;
        // y runs inward, so that outward is "up".
        float angle = fan.angle(e.getX(), e.getY()), x = along(angle), y = -fan.r(e.getX(), e.getY());
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && (-y < r0 || -y > r1 || angle < a0 - 6 || angle > a1 + 6)) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = anchor = x;
                downY = y;
                screenX = e.getRawX();
                screenY = e.getRawY();
                moved = scrubbing = done = bumped = pie = false;
                removeCallbacks(held);
                postDelayed(held, HOLD_MS);
                break;
            case MotionEvent.ACTION_MOVE:
                if (pie) host.pieMove(e.getRawX(), e.getRawY());
                if (done || windows == null) break;
                float dx = (x - downX) * finger.mmX, dy = (y - downY) * finger.mmY;
                if (Math.hypot(dx, dy) > 1.5f) { moved = true; removeCallbacks(held); }
                if (!scrubbing && Math.abs(dy) > FLICK_MM && Math.abs(dy) > Math.abs(dx) * 1.3f) {
                    done = true;
                    step(dy < 0 ? 1 : -1); // content moves with the thumb, as in the three-finger swipe
                } else if (!scrubbing && Math.abs(dx) > START_MM && Math.abs(dx) > Math.abs(dy)) {
                    scrubbing = true;
                    anchor = downX;
                }
                while (scrubbing && Math.abs(x - anchor) * finger.mmX >= STEP_MM) {
                    int way = x > anchor ? 1 : -1, next = shown + way;
                    anchor += way * STEP_MM / finger.mmX;
                    if (next >= 0 && next < windows.length()) { bumped = false; go(next); }
                    else if (!bumped) { bumped = true; host.feel(END); }
                }
                break;
            case MotionEvent.ACTION_UP:
                if (!moved && !done && windows != null) tap(x);
                // fall through
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(held);
                if (pie) { pie = false; host.pieEnd(e.getActionMasked() == MotionEvent.ACTION_UP); }
                scrubbing = false;
                break;
            default:
        }
        return true;
    }

    private void step(int way) {
        for (int i = 0; i < spaces.length(); i++) {
            if (!spaces.optJSONObject(i).optBoolean("focused")) continue;
            JSONObject next = spaces.optJSONObject(i + way);
            if (next == null) host.feel(END);
            else { host.feel(SPACE); host.workspace(next.optInt("index")); }
            return;
        }
        host.feel(END);
    }

    private void tap(float x) {
        int i = at(x);
        if (i >= 0) go(i);
    }
    private int at(float x) {
        float left = areaLeft() - offset;
        for (int i = 0; i < windows.length(); i++) {
            float w = width(i);
            if (x >= left && x < left + w) return i;
            left += w + look.dp(3);
        }
        return -1;
    }
    /** The window under the thumb when it landed, or null. */
    JSONObject held() { return windows == null || at(downX) < 0 ? null : windows.optJSONObject(at(downX)); }

    // ---- drawing ----

    private float dots() { return look.dp(26); }
    private float areaLeft() { return dotsRight ? 0 : dots(); }
    private float areaWidth() { return length() - dots(); }
    private float width(int i) {
        float widest = 1;
        for (int k = 0; k < windows.length(); k++) widest = Math.max(widest, windows.optJSONObject(k).optInt("w"));
        float each = Math.max(look.dp(76), look.dp(120) * windows.optJSONObject(i).optInt("w") / widest);
        return windows.length() == 1 ? areaWidth() : each;
    }

    @Override protected void onDraw(Canvas c) {
        if (fan == null) return;
        float r = (r1 - r0) / 2, gap = look.dp(3);
        if (windows == null || windows.length() == 0) {
            float from = windows == null ? 0 : areaLeft(), to = windows == null ? length() : areaLeft() + areaWidth();
            box.setColor(look.high);
            piece(c, from, to, r);
            text.setColor(look.dim);
            write(c, windows == null ? "Windows –" : "No windows here", from, to);
        }
        if (windows == null) return;
        drawDots(c);
        if (windows.length() == 0) return;

        float total = -gap, before = 0;
        for (int i = 0; i < windows.length(); i++) {
            if (i < shown) before += width(i) + gap;
            total += width(i) + gap;
        }
        float target = shown < 0 ? offset : before + width(shown) / 2 - areaWidth() / 2;
        target = total <= areaWidth() ? (total - areaWidth()) / 2 : Finger.clamp(target, 0, total - areaWidth());
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(0.05f, (now - lastDraw) / 1000f);
        lastDraw = now;
        offset = jump ? target : offset + (target - offset) * Math.min(1, dt * 16);
        jump = false;

        float x = areaLeft() - offset;
        for (int i = 0; i < windows.length(); i++) {
            float w = width(i), from = Math.max(x, areaLeft()), to = Math.min(x + w, areaLeft() + areaWidth());
            x += w + gap;
            if (to - from < look.dp(8)) continue; // slid out at the end
            box.setColor(i == shown ? look.primary : look.high);
            piece(c, from, to, i == shown ? r : look.dp(12));
            if (to - from < look.dp(40)) continue;
            text.setColor(i == shown ? look.onPrimary : look.onSurface);
            write(c, TextUtils.ellipsize(windows.optJSONObject(i).optString("name"), text, to - from - look.dp(18), TextUtils.TruncateAt.END).toString(), from, to);
        }
        if (Math.abs(target - offset) > 0.5f) postInvalidateOnAnimation();
    }

    /** One dot per workspace, in the direction to flick for it: the next one is further out. */
    private void drawDots(Canvas c) {
        int n = spaces.length();
        float a = angleAt(dotsRight ? length() - look.dp(9) : look.dp(9)), gap = Math.min(look.dp(13), (r1 - r0 - look.dp(8)) / Math.max(1, n));
        for (int i = 0; i < n; i++) {
            JSONObject s = spaces.optJSONObject(i);
            boolean here = s.optBoolean("focused");
            box.setColor(here ? look.tertiary : s.optInt("windows") > 0 ? look.dim : look.high);
            float r = mid + (i - (n - 1) / 2f) * gap;
            c.drawCircle(fan.x(r, a), fan.y(r, a), look.dp(here ? 5 : 3.5f), box);
        }
    }
}
