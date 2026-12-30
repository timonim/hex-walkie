package local.hexwalkie;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** Where this thumb reaches: a circle around its joint, measured from one sweep across the screen. */
final class ThumbFit {
    final boolean measured, right;
    /** Pixels in the touchpad screen; top is the highest point the thumb touched. */
    final float cx, cy, radius, top;

    private ThumbFit(boolean measured, boolean right, float cx, float cy, float radius, float top) {
        this.measured = measured; this.right = right; this.cx = cx; this.cy = cy; this.radius = radius; this.top = top;
    }

    static ThumbFit load(SharedPreferences p) {
        return new ThumbFit(p.contains("thumbR"), p.getBoolean("thumbRight", true), p.getFloat("thumbX", 0), p.getFloat("thumbY", 0),
                p.getFloat("thumbR", 0), p.getFloat("thumbTop", 0));
    }
    void save(SharedPreferences p) {
        p.edit().putBoolean("thumbRight", right).putFloat("thumbX", cx).putFloat("thumbY", cy).putFloat("thumbR", radius)
                .putFloat("thumbTop", top).apply();
    }

    /** How far a row at height y must stay from the far edge for the thumb to reach all of it. */
    float farInset(float y, float width) {
        if (!measured) return 0;
        double d = radius * radius - (y - cy) * (y - cy);
        float reach = d > 0 ? (float) Math.sqrt(d) : 0;
        return Finger.clamp(right ? cx - reach : width - (cx + reach), 0, width * 0.28f);
    }

    /** Least-squares circle through the sweep, or null if it doesn't look like a thumb's arc. */
    static ThumbFit from(List<float[]> pts, float width, Finger f) {
        int n = pts.size();
        if (n < 8) return null;
        double mx = 0, my = 0, length = 0, top = Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            float[] p = pts.get(i);
            mx += p[0] / n;
            my += p[1] / n;
            top = Math.min(top, p[1]);
            if (i > 0) length += Math.hypot((p[0] - pts.get(i - 1)[0]) * f.mmX, (p[1] - pts.get(i - 1)[1]) * f.mmY);
        }
        if (length < 30) return null;
        double suu = 0, svv = 0, suv = 0, a = 0, b = 0;
        for (float[] p : pts) {
            double u = p[0] - mx, v = p[1] - my, s = u * u + v * v;
            suu += u * u; svv += v * v; suv += u * v; a += u * s / 2; b += v * s / 2;
        }
        double det = suu * svv - suv * suv;
        if (Math.abs(det) < 1e-6) return null;
        double u = (a * svv - b * suv) / det, v = (b * suu - a * suv) / det, r = Math.sqrt(u * u + v * v + (suu + svv) / n);
        double mm = r * f.mmX;
        // The joint is below the arc; a real thumb's radius is a few centimetres.
        if (mm < 25 || mm > 120 || v <= 0) return null;
        return new ThumbFit(true, mx + u > width / 2, (float) (mx + u), (float) (my + v), (float) r, (float) top);
    }

    /** Draws the sweep and hands over the result, null if it wasn't usable. */
    static final class Sweep extends View {
        interface Done { void result(ThumbFit fit); }
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final List<float[]> pts = new ArrayList<>();
        private final Done done;

        Sweep(Context c, Look look, Done d) {
            super(c);
            done = d;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(look.dp(30));
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setColor(look.primary);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { path.rewind(); pts.clear(); path.moveTo(x, y); }
            else path.lineTo(x, y);
            pts.add(new float[] {x, y});
            invalidate();
            if (a == MotionEvent.ACTION_UP) done.result(from(pts, getWidth(), new Finger(getContext())));
            return true;
        }
        @Override protected void onDraw(Canvas c) { c.drawPath(path, line); }
    }
}
