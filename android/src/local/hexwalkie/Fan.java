package local.hexwalkie;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * The thumb's own coordinates: r is the distance from its joint, and the angle, in degrees, is 0 straight above the joint
 * and grows as the thumb folds down across the screen. The same numbers serve both hands.
 */
final class Fan {
    /** Android takes downward swipes that start below this for its own one-handed mode, and a thumb has to curl to get there. */
    private static final float LOW_DP = 82;
    /** Beyond the thumb's easy reach: the pad goes on this far, or in the dark the windows' arc lies there. */
    static final float BAR_DP = 49;
    final float cx, cy, reach, near, width, height, dp; // near: where the screen starts, for a joint outside it
    final boolean right;
    private final Path path = new Path();
    private final RectF oval = new RectF();

    private Fan(float cx, float cy, float reach, boolean right, float width, float height, float dp) {
        this.cx = cx; this.cy = cy; this.right = right; this.width = width; this.height = height; this.dp = dp;
        near = (float) Math.hypot(Math.max(0, Math.max(-cx, cx - width)), Math.max(0, cy - height));
        float r = Math.min(reach + 8 * dp, cy - 190 * dp), side = (right ? cx : width - cx) - (8 + BAR_DP) * dp;
        if (r > side && r < side * 1.2f) r = side; // a little less, and the whole arc fits the screen
        this.reach = Math.max(near + 215 * dp, r); // room to read above it
    }

    static Fan of(ThumbFit fit, float width, float height, float dp) {
        if (fit.measured) {
            Fan f = new Fan(fit.cx, fit.cy, fit.radius, fit.right, width, height, dp);
            float[] a = f.span(f.reach + 3 * dp, f.reach + BAR_DP * dp);
            if (a[1] - a[0] > 45) return f; // otherwise too little of it is on this screen
        }
        return new Fan(fit.right ? width * 0.93f : width * 0.07f, height * 0.9f, width * 0.84f, fit.right, width, height, dp);
    }

    float r(float x, float y) { return (float) Math.hypot(x - cx, y - cy); }
    float angle(float x, float y) { return (float) Math.toDegrees(Math.atan2(right ? cx - x : x - cx, cy - y)); }
    float x(float r, float a) { double s = r * Math.sin(Math.toRadians(a)); return (float) (right ? cx - s : cx + s); }
    float y(float r, float a) { return (float) (cy - r * Math.cos(Math.toRadians(a))); }
    float screenAngle(float a) { return right ? 270 - a : 270 + a; } // as Canvas counts
    static float degrees(float length, float r) { return (float) Math.toDegrees(length / r); }

    /** The angles between which a band stays on the screen. */
    float[] span(float r0, float r1) {
        float lo = 45, hi = 45;
        while (lo > -60 && inside(r0, r1, lo - 0.5f)) lo -= 0.5f;
        while (hi < 150 && inside(r0, r1, hi + 0.5f)) hi += 0.5f;
        return new float[] {lo, hi};
    }
    private boolean inside(float r0, float r1, float a) { return inside(x(r0, a), y(r0, a)) && inside(x(r1, a), y(r1, a)); }
    private boolean inside(float x, float y) { return x > 7 * dp && x < width - 7 * dp && y < height - LOW_DP * dp; }

    /** The biggest circle in the hollow inside this radius, by the joint, as {x, y, radius}. */
    float[] hollow(float r0) {
        float[] best = {0, 0, 0};
        float side = 8 * dp, step = 3 * dp;
        for (float x = side; x < width - side; x += step)
            for (float y = Math.max(0, cy - r0); y < height - LOW_DP * dp; y += step) {
                float r = Math.min(Math.min(r0 - 5 * dp - r(x, y), height - LOW_DP * dp - y), Math.min(x, width - x) - side);
                if (r > best[2]) best = new float[] {x, y, r};
            }
        return best;
    }

    /** A piece of a band with round corners. */
    void draw(Canvas c, Paint p, float r0, float r1, float a0, float a1, float corner) {
        corner = Math.min(corner, Math.min((r1 - r0) / 2, (float) Math.toRadians(a1 - a0) * (r0 + r1) / 4) - 0.5f);
        if (corner <= 0) return;
        float in = r0 + corner, out = r1 - corner, half = (a1 - a0) / 2;
        float cutIn = Math.min(half, degrees(corner, in)), cutOut = Math.min(half, degrees(corner, out)), way = right ? -1 : 1;
        path.rewind();
        oval.set(cx - out, cy - out, cx + out, cy + out);
        path.arcTo(oval, screenAngle(a0 + cutOut), way * (a1 - a0 - 2 * cutOut), true);
        oval.set(cx - in, cy - in, cx + in, cy + in);
        path.arcTo(oval, screenAngle(a1 - cutIn), -way * (a1 - a0 - 2 * cutIn));
        path.close();
        p.setStyle(Paint.Style.FILL_AND_STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(corner * 2);
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** Text along the arc, always reading from left to right. */
    void write(Canvas c, String s, Paint p, float r, float a0, float a1) {
        oval.set(cx - r, cy - r, cx + r, cy + r);
        path.rewind();
        path.addArc(oval, screenAngle(right ? a1 : a0), a1 - a0);
        c.drawTextOnPath(s, path, 0, -(p.ascent() + p.descent()) / 2, p);
    }
}
