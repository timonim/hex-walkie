package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The PC's windows in their real order. Slide the thumb to walk through them, tap one to go there, flick up or down for
 * another workspace, hold to see everything.
 */
final class WindowBar extends View {
    static final int TICK = 0, END = 1, SPACE = 2, HOLD = 3;
    interface Host { void focus(String id); void workspace(int index); void spread(); void feel(int what); }

    private static final float STEP_MM = 8, START_MM = 3, FLICK_MM = 6;
    private static final int HOLD_MS = 450, SETTLE_MS = 900;
    private final Look look;
    private Host host;
    private final Finger finger;
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    boolean dotsRight; // the workspace dots sit away from the thumb

    private JSONArray windows, spaces; // null while unknown
    private int shown = -1; // the highlighted window
    private String wanted; // asked for, not confirmed by the PC yet
    private long wantedAt, lastDraw;
    private float offset;
    private boolean jump = true;
    private float downX, downY, anchor;
    private boolean moved, scrubbing, done, bumped;
    private final Runnable held = () -> { if (!moved && !done && windows != null) { done = true; host.feel(HOLD); host.spread(); } };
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
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = anchor = x;
                downY = y;
                moved = scrubbing = done = bumped = false;
                postDelayed(held, HOLD_MS);
                break;
            case MotionEvent.ACTION_MOVE:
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
        float left = areaLeft() - offset;
        for (int i = 0; i < windows.length(); i++) {
            float w = width(i);
            if (x >= left && x < left + w) { go(i); return; }
            left += w + look.dp(3);
        }
    }

    // ---- drawing ----

    private float dots() { return look.dp(26); }
    private float areaLeft() { return dotsRight ? 0 : dots(); }
    private float areaWidth() { return getWidth() - dots(); }
    private float width(int i) {
        float widest = 1;
        for (int k = 0; k < windows.length(); k++) widest = Math.max(widest, windows.optJSONObject(k).optInt("w"));
        float each = Math.max(look.dp(76), look.dp(120) * windows.optJSONObject(i).optInt("w") / widest);
        return windows.length() == 1 ? areaWidth() : each;
    }

    @Override protected void onDraw(Canvas c) {
        float h = getHeight(), r = h / 2, gap = look.dp(3), mid = h / 2 - (text.ascent() + text.descent()) / 2;
        if (windows == null || windows.length() == 0) {
            box.setColor(look.high);
            c.drawRoundRect(windows == null ? 0 : areaLeft(), 0, windows == null ? getWidth() : areaLeft() + areaWidth(), h, r, r, box);
            text.setColor(look.dim);
            c.drawText(windows == null ? "Windows –" : "No windows here", getWidth() / 2f, mid, text);
        }
        if (windows == null) return;
        drawDots(c, h);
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

        c.save();
        clip.rewind();
        clip.addRoundRect(areaLeft(), 0, areaLeft() + areaWidth(), h, r, r, Path.Direction.CW);
        c.clipPath(clip);
        float x = areaLeft() - offset;
        for (int i = 0; i < windows.length(); i++) {
            float w = width(i), round = i == shown ? r : look.dp(8);
            box.setColor(i == shown ? look.primary : look.high);
            c.drawRoundRect(x, 0, x + w, h, round, round, box);
            text.setColor(i == shown ? look.onPrimary : look.onSurface);
            String name = TextUtils.ellipsize(windows.optJSONObject(i).optString("name"), text, w - look.dp(18), TextUtils.TruncateAt.END).toString();
            c.drawText(name, x + w / 2, mid, text);
            x += w + gap;
        }
        c.restore();
        if (Math.abs(target - offset) > 0.5f) postInvalidateOnAnimation();
    }

    /** One dot per workspace, stacked as they are on the PC. */
    private void drawDots(Canvas c, float h) {
        int n = spaces.length();
        float x = dotsRight ? getWidth() - look.dp(8) : look.dp(8), gap = Math.min(look.dp(13), (h - look.dp(8)) / Math.max(1, n));
        for (int i = 0; i < n; i++) {
            JSONObject s = spaces.optJSONObject(i);
            boolean here = s.optBoolean("focused");
            box.setColor(here ? look.tertiary : s.optInt("windows") > 0 ? look.dim : look.high);
            c.drawCircle(x, h / 2 + (i - (n - 1) / 2f) * gap, look.dp(here ? 5 : 3.5f), box);
        }
    }
}
