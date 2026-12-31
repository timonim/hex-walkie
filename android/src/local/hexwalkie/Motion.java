package local.hexwalkie;

/** How far the pointer goes for what the thumb does. Millimetres in, PC pixels out. No Android in here, so it can be tested. */
final class Motion {
    // Pixels per millimetre: fine enough for a small button when slow, across a 2560 pixel screen in one swipe when fast.
    private static final float FINE = 8.5f, COARSE = 60, SLOW = 16, QUICK = 130; // the last two in mm per second
    private static final float COAST_MS = 105, COAST_FROM = 900, COAST_MAX = 6500; // pixels per second
    private static final float DEFAULT = 1.83f; // tuned by hand on a 2560 pixel screen
    float scale = DEFAULT;
    float vx, vy; // pixels per second
    private float mmps;

    static float scale(float chosen) { return DEFAULT * chosen; }
    static float gain(float mmps) {
        float t = Math.max(0, Math.min(1, (mmps - SLOW) / (QUICK - SLOW)));
        return FINE + (COARSE - FINE) * t;
    }

    void start() { vx = vy = mmps = 0; }

    /** Pixels to move, as {x, y}. */
    float[] move(float dx, float dy, float ms) {
        ms = Math.max(1, ms);
        float keep = (float) Math.exp(-ms / 18), now = (float) Math.hypot(dx, dy) / ms * 1000;
        mmps = keep * mmps + (1 - keep) * now;
        float g = gain(mmps) * scale;
        vx = keep * vx + (1 - keep) * dx * g / ms * 1000;
        vy = keep * vy + (1 - keep) * dy * g / ms * 1000;
        return new float[] {dx * g, dy * g};
    }

    /** The thumb left after resting for this long. True if the pointer flies on. */
    boolean thrown(float restedMs) {
        float v = (float) Math.hypot(vx, vy);
        if (restedMs > 35 || v < COAST_FROM * scale) return false;
        float cap = Math.min(1, COAST_MAX / v);
        vx *= cap;
        vy *= cap;
        return true;
    }
    /** One step of flying on, or null once it has stopped. */
    float[] coast(float ms) {
        if (Math.hypot(vx, vy) < 60) return null;
        float keep = (float) Math.exp(-ms / COAST_MS), way = COAST_MS / 1000 * (1 - keep);
        float[] d = {vx * way, vy * way};
        vx *= keep;
        vy *= keep;
        return d;
    }
}
