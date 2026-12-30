package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/**
 * Hold, then slide towards an action and let go. Only the direction counts, so it can be learned and done without looking.
 * Letting go without sliding does the middle one; sliding back to the middle cancels. Takes no touches itself.
 */
final class Pie extends View {
    interface Host {
        /** Opens the pie for what is held, at a place on the screen. False if there is nothing to offer now. */
        boolean pieOpen(View from, float x, float y);
        void pieMove(float x, float y);
        void pieEnd(boolean act);
        void feel(int what);
    }

    static final class Slice {
        final String label, command;
        Slice(String label, String command) { this.label = label; this.command = command; }
    }

    static final int NOTHING = -1;
    private static final float START_MM = 4, BACK_MM = 2.5f, STICKY = 6; // degrees past the border before it changes
    private static final int OPEN_MS = 110;
    private final Look look;
    private final Finger finger;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Slice[] slices; // clockwise from the right; null where there is none
    private Slice middle; // null if letting go in the middle does nothing
    private String title;
    private float fromX, fromY;
    private int chosen;
    private boolean slid;
    private long openedAt;

    Pie(Context c, Look look) {
        super(c);
        this.look = look;
        finger = new Finger(c);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Look.weight(600));
        setVisibility(GONE);
    }

    boolean isOpen() { return slices != null; }

    /** title: what it is about, or null. */
    void open(String title, Slice middle, Slice[] slices, float x, float y) {
        this.title = title;
        this.middle = middle;
        this.slices = slices;
        fromX = x;
        fromY = y;
        chosen = NOTHING;
        slid = false;
        openedAt = SystemClock.uptimeMillis();
        setVisibility(VISIBLE);
        invalidate();
    }

    /** True if another action is now chosen. */
    boolean move(float x, float y) {
        float dx = (x - fromX) * finger.mmX, dy = (y - fromY) * finger.mmY;
        double far = Math.hypot(dx, dy);
        int now = chosen;
        if (far < (chosen == NOTHING ? START_MM : BACK_MM)) now = NOTHING;
        else {
            double angle = Math.toDegrees(Math.atan2(dy, dx)), best = 46;
            if (chosen != NOTHING && slices[chosen] != null) best = off(angle, chosen) - STICKY;
            if (chosen != NOTHING && best > 46) { now = NOTHING; best = 46; }
            for (int i = 0; i < slices.length; i++) if (slices[i] != null && off(angle, i) < best) { best = off(angle, i); now = i; }
        }
        if (now == chosen) return false;
        chosen = now;
        slid = true;
        invalidate();
        return true;
    }
    private static double off(double angle, int slice) { return Math.abs(Math.IEEEremainder(angle - 45 * slice, 360)); }

    /** What to do, or null for nothing. */
    Slice close() {
        Slice s = current();
        slices = null;
        setVisibility(GONE);
        return s;
    }
    private Slice current() { return slices == null ? null : chosen != NOTHING ? slices[chosen] : slid ? null : middle; }

    @Override protected void onDraw(Canvas c) {
        if (slices == null) return;
        float t = Math.min(1, (SystemClock.uptimeMillis() - openedAt) / (float) OPEN_MS), grow = 1 - (1 - t) * (1 - t) * 0.3f;
        float r = look.dp(112) * grow, edge = look.dp(118);
        // Near an edge the picture moves inward so every label can be read; the thumb's own place still counts.
        float x = Finger.clamp(fromX, edge, getWidth() - edge), y = Finger.clamp(fromY, edge + look.dp(56), getHeight() - edge);
        p.setColor(look.container);
        c.drawCircle(x, y, r + look.dp(5), p);
        p.setColor(look.high);
        c.drawCircle(x, y, r, p);
        if (chosen != NOTHING) {
            p.setColor(look.primary);
            c.drawArc(x - r, y - r, x + r, y + r, 45 * chosen - 22.5f, 45, true, p);
        }
        p.setColor(look.container);
        c.drawCircle(x, y, look.dp(34), p);
        text.setTextSize(look.dp(13));
        float line = look.dp(15), base = -(text.ascent() + text.descent()) / 2;
        for (int i = 0; i < slices.length; i++) {
            if (slices[i] == null) continue;
            text.setColor(i == chosen ? look.onPrimary : look.onSurface);
            float lx = x + (float) Math.cos(Math.toRadians(45 * i)) * r * 0.69f, ly = y + (float) Math.sin(Math.toRadians(45 * i)) * r * 0.69f;
            String[] words = slices[i].label.split(" ");
            for (int k = 0; k < words.length; k++) c.drawText(words[k], lx, ly + base + (k - (words.length - 1) / 2f) * line, text);
        }
        // The thumb hides the middle, so what letting go will do is also written above.
        Slice s = current();
        String now = (title == null ? "" : title + ": ") + (s != null ? s.label : slid || middle == null ? "Nothing" : "");
        text.setTextSize(look.dp(17));
        float w = Math.min(getWidth() - look.dp(16), text.measureText(now) + look.dp(36)), h = look.dp(40), top = y - look.dp(112) - h - look.dp(12);
        float mid = Finger.clamp(x, w / 2 + look.dp(8), getWidth() - w / 2 - look.dp(8));
        p.setColor(s != null ? look.primary : look.high);
        c.drawRoundRect(mid - w / 2, top, mid + w / 2, top + h, h / 2, h / 2, p);
        text.setColor(s != null ? look.onPrimary : look.dim);
        c.drawText(now, mid, top + h / 2 - (text.ascent() + text.descent()) / 2, text);
        if (t < 1) postInvalidateOnAnimation();
    }
}
