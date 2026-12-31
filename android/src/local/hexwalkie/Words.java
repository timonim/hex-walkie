package local.hexwalkie;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/**
 * What was heard and what came of it, in the space outside the arcs. Its lower edge follows them, and long texts run on
 * down beside the curve. While you speak, your voice runs along that edge.
 */
final class Words extends View {
    private static final int[] SIZES = {34, 30, 26, 23, 20, 17, 15}; // dp; the biggest that fits
    private static final float CORNER = 28, SIDE = 7, PAD = 18, NARROW = 120, VOICE = 40;
    private static final int BARS = 64, BAR_MS = 45, SETTLE_MS = 360;

    private final Look look;
    private final Walkie w;
    private final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG), bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path(), hole = new Path();
    private Fan fan;
    private float edge; // the radius where this ends
    private int cutout;

    private String main = "", foot = "";
    private int mainColor, footColor, biggest = SIZES[0];
    private boolean voice, live; // voice: the bars are there; live: and growing
    private boolean onRight; // the main text is Hebrew, so what is under it goes to that side too
    private StaticLayout mainLines, footLines;
    private float mainY, footY;
    private final float[] levels = new float[BARS];
    private int heard; // how many bars so far
    private long barAt, settleAt = -SETTLE_MS;
    private float shown = 1;
    private ValueAnimator anim;

    Words(Context c, Look look, Walkie w) {
        super(c);
        this.look = look;
        this.w = w;
        back.setColor(look.pad);
        back.setStyle(Paint.Style.FILL_AND_STROKE);
        back.setStrokeJoin(Paint.Join.ROUND);
        bar.setStrokeCap(Paint.Cap.ROUND);
        bar.setStrokeWidth(look.dp(3.5f));
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    void cutout(int top) { if (cutout != top) { cutout = top; layOut(); } }
    void place(Fan f, float edge) { fan = f; this.edge = edge; shapeUp(); layOut(); }

    boolean covers(float x, float y) { return fan != null && fan.r(x, y) > edge && y < fan.cy; }

    /** biggest: the largest text size to use, in dp. voice: show it along the edge; live: it is being recorded now. */
    void show(String main, int mainColor, int biggest, String foot, int footColor, boolean voice, boolean live) {
        if (live && !this.live) heard = 0;
        boolean other = !main.equals(this.main), same = !other && foot.equals(this.foot) && mainColor == this.mainColor
                && footColor == this.footColor && biggest == this.biggest && voice == this.voice && live == this.live;
        if (same) return;
        this.main = main;
        this.mainColor = mainColor;
        this.biggest = biggest;
        this.foot = foot;
        this.footColor = footColor;
        if (this.voice && !voice) settleAt = SystemClock.uptimeMillis();
        this.voice = voice;
        this.live = live;
        setContentDescription(foot.isEmpty() ? main : main + ". " + foot);
        layOut();
        if (!other) return;
        if (anim != null) anim.cancel();
        boolean settling = SystemClock.uptimeMillis() - settleAt < SETTLE_MS && ValueAnimator.areAnimatorsEnabled();
        shown = settling ? -0.33f : 0; // -0.33 is not there yet: the words come once the voice has made room
        anim = ValueAnimator.ofFloat(shown, 1).setDuration(260);
        if (settling) anim.setStartDelay(200);
        anim.setInterpolator(new android.view.animation.PathInterpolator(0.16f, 1, 0.3f, 1));
        anim.addUpdateListener(a -> { shown = (float) a.getAnimatedValue(); invalidate(); });
        anim.start();
    }

    // ---- where things go ----

    private void shapeUp() {
        float c = look.dp(CORNER), in = look.dp(SIDE) + c;
        shape.rewind();
        shape.addRect(in, in, fan.width - in, fan.cy, Path.Direction.CW);
        hole.rewind();
        hole.addCircle(fan.cx, fan.cy, edge + c, Path.Direction.CW);
        shape.op(hole, Path.Op.DIFFERENCE);
        // Beyond the joint the circle comes away from the side again; nothing belongs there.
        hole.rewind();
        if (fan.right) hole.addRect(fan.cx, fan.cy - edge * 0.8f, fan.width, fan.height, Path.Direction.CW);
        else hole.addRect(0, fan.cy - edge * 0.8f, fan.cx, fan.height, Path.Direction.CW);
        shape.op(hole, Path.Op.DIFFERENCE);
        back.setStrokeWidth(2 * c);
    }

    /** How far the curve comes into the text's column between here and the bottom of a line. */
    private float cut(float bottom, float side, float wide) {
        float r = edge + look.dp(PAD - 4) + (voice ? look.dp(VOICE) : 0), up = fan.cy - bottom;
        if (up >= r) return 0;
        float half = (float) Math.sqrt(r * r - up * up), end = fan.right ? fan.cx - half : fan.width - fan.cx - half;
        return Math.max(0, side + wide - end);
    }

    private StaticLayout lines(String s, int size, int weight, int color, float top, int most) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(look.dp(size));
        p.setTypeface(Look.weight(weight));
        p.setColor(color);
        if (size >= 26) p.setLetterSpacing(-0.015f);
        float side = look.dp(SIDE + PAD), wide = fan.width - 2 * side, tall = p.getFontMetricsInt(null) * 1.08f;
        int n = 0;
        int[] cuts = new int[40];
        while (n < Math.min(most, cuts.length)) {
            float cut = cut(top + (n + 1) * tall, side, wide);
            if (wide - cut < look.dp(most > 3 ? NARROW : NARROW * 0.7f)) break; // what is under the text may go further down
            cuts[n++] = Math.round(cut);
        }
        if (n == 0) return null;
        int[] none = new int[cuts.length];
        for (int i = n; i < cuts.length; i++) cuts[i] = cuts[n - 1];
        return StaticLayout.Builder.obtain(s, 0, s.length(), p, Math.round(wide)).setLineSpacing(0, 1.08f).setIncludePad(false)
                .setUseLineSpacingFromFallbacks(false).setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setAlignment(onRight && !rtl(s) ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL)
                .setIndents(fan.right ? none : cuts, fan.right ? cuts : none).setMaxLines(n).setEllipsize(TextUtils.TruncateAt.END)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY).build();
    }
    private static boolean rtl(String s) { return TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(s, 0, s.length()); }
    private static boolean whole(StaticLayout l) {
        int last = l.getLineCount() - 1;
        return last < 0 || l.getEllipsisCount(last) == 0 && l.getLineEnd(last) == l.getText().length();
    }

    private float end(float top) {
        return footLines != null ? footY + footLines.getHeight() : mainLines != null ? top + mainLines.getHeight() : top;
    }

    private void layOut() {
        mainLines = footLines = null;
        onRight = rtl(main);
        if (fan == null) return;
        float top = Math.max(cutout + look.dp(6), look.dp(SIDE + PAD)), gap = look.dp(10);
        float flat = fan.cy - edge - look.dp(PAD) - (voice ? look.dp(VOICE) : 0); // above here the lines have their full width
        mainY = top;
        boolean fits = false;
        for (boolean curve : new boolean[] {false, true}) { // beside the curve only if it would get small otherwise
            for (int size : SIZES) {
                if (fits || size > biggest || !curve && size < 17 && size < biggest) continue;
                mainLines = lines(main, size, size >= 26 ? 600 : 500, mainColor, top, 40);
                if (mainLines == null) continue;
                footY = top + mainLines.getHeight() + gap;
                footLines = foot.isEmpty() ? null : lines(foot, 14, 600, footColor, footY, 3);
                fits = whole(mainLines) && (foot.isEmpty() || footLines != null && whole(footLines)) && (curve || end(top) <= flat);
            }
        }
        if (mainLines != null && !foot.isEmpty() && (footLines == null || !whole(footLines))) { // the text took all the room, so give the last lines back
            int keep = mainLines.getLineCount();
            while (--keep > 0 && (footLines == null || !whole(footLines))) {
                mainLines = lines(main, SIZES[SIZES.length - 1], 500, mainColor, top, keep);
                footY = top + mainLines.getHeight() + gap;
                footLines = lines(foot, 14, 600, footColor, footY, 2);
            }
        }
        // Short texts sit low, near the keys.
        float free = flat - end(top);
        if (free > 0) { mainY += free; footY += free; }
        invalidate();
    }

    // ---- drawing ----

    @Override protected void onDraw(Canvas c) {
        if (fan == null) return;
        c.drawPath(shape, back);
        if (voice || SystemClock.uptimeMillis() - settleAt < SETTLE_MS) drawVoice(c);
        float side = look.dp(SIDE + PAD), rise = (1 - shown) * look.dp(14);
        int alpha = Math.round(255 * Math.max(0, Math.min(1, 0.25f + 0.75f * shown)));
        draw(c, mainLines, side, mainY + rise, alpha);
        draw(c, footLines, side, footY + rise, alpha);
    }
    private static void draw(Canvas c, StaticLayout l, float x, float y, int alpha) {
        if (l == null) return;
        l.getPaint().setAlpha(alpha);
        c.save();
        c.translate(x, y);
        l.draw(c);
        c.restore();
    }

    /** One bar for each moment, the newest at the side of the hand, like the marks on the scroll strip. */
    private void drawVoice(Canvas c) {
        long now = SystemClock.uptimeMillis();
        if (live && now - barAt >= BAR_MS) {
            barAt = now;
            levels[heard++ % BARS] = w.level;
        }
        float mid = edge + look.dp(24), step = Fan.degrees(look.dp(7), mid), side = look.dp(SIDE + 14);
        bar.setColor(live ? mainColor : look.dim);
        float a = 0;
        while (within(fan.x(mid, a - step), side)) a -= step; // starts at the edge of the screen
        for (int i = 0; i < Math.min(heard, BARS); i++, a += step) {
            if (!within(fan.x(mid, a), side)) break;
            float left = voice ? 1 : Math.max(0, Math.min(1, 1 - ((now - settleAt) - i * 3f) / 160)); // from the hand outward
            if (left == 0) continue;
            float half = look.dp((1 + 13 * levels[(heard - 1 - i) % BARS]) * left);
            c.drawLine(fan.x(mid - half, a), fan.y(mid - half, a), fan.x(mid + half, a), fan.y(mid + half, a), bar);
        }
        if (live || !voice) postInvalidateOnAnimation();
    }
    private boolean within(float x, float side) { return x > side && x < fan.width - side; }
}
