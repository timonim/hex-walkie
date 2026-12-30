package local.hexwalkie;

import android.content.Context;
import android.util.DisplayMetrics;

/** Makes the touch messages for the PC's touchpad (touchpad.py), in real millimetres. */
final class Finger {
    private static final float UNITS_PER_MM = 40;
    final float mmX, mmY; // per pixel

    Finger(Context c) {
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        mmX = 25.4f / m.xdpi;
        mmY = 25.4f / m.ydpi;
    }

    /** ids[i] at (x[i], y[i]) in millimetres; n = 0 means all lifted. */
    static byte[] frame(int n, int[] ids, float[] x, float[] y) {
        byte[] m = new byte[2 + 5 * n];
        m[0] = 'T';
        m[1] = (byte) n;
        for (int i = 0, at = 2; i < n; i++, at += 5) {
            int ux = Math.max(0, Math.round(x[i] * UNITS_PER_MM)), uy = Math.max(0, Math.round(y[i] * UNITS_PER_MM));
            m[at] = (byte) ids[i];
            m[at + 1] = (byte) (ux >> 8);
            m[at + 2] = (byte) ux;
            m[at + 3] = (byte) (uy >> 8);
            m[at + 4] = (byte) uy;
        }
        return m;
    }

    private static final int[] IDS = {0, 1, 2, 3, 4};

    /** One thumb standing in for several fingers side by side, moved by (dx, dy) mm from where they landed. */
    static byte[] together(int fingers, float dx, float dy) {
        float[] x = new float[fingers], y = new float[fingers];
        float half = 4 * (fingers - 1);
        dx = clamp(dx, half - 33, 33 - half); // the PC's pad is 68 x 170 mm
        dy = clamp(dy, -70, 60);
        for (int i = 0; i < fingers; i++) { x[i] = 34 - half + 8 * i + dx; y[i] = 75 + dy; }
        return frame(fingers, IDS, x, y);
    }
    static byte[] lifted() { return frame(0, IDS, null, null); }
    static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
