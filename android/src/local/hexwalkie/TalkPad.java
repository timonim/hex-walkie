package local.hexwalkie;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** The big hold-to-talk shape. It bursts open while listening, moves with your voice, and turns while sending. */
final class TalkPad extends View {
    static final int IDLE = 0, LISTENING = 1, SENDING = 2;
    private static final int POINTS = 180;
    // Petals and how deep they are, per state.
    private static final int[] PETALS = {9, 12, 4};
    private static final float[] DEPTH = {0.045f, 0.09f, 0.11f}, SIZE = {0.86f, 0.93f, 0.72f};

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Walkie w;
    private int state = IDLE, from = IDLE;
    private float blend = 1, loud, angle;
    private final float size;
    private long last;
    private String label = "";
    private ValueAnimator anim;

    TalkPad(Context c, Look look, Walkie w) {
        super(c);
        this.w = w;
        ink.setTextAlign(Paint.Align.CENTER);
        size = look.dp(22);
        ink.setTypeface(Look.weight(700));
    }

    void show(int newState, String text, int back, int front) {
        fill.setColor(back);
        ink.setColor(front);
        label = text;
        setContentDescription(text);
        if (newState != state) {
            from = state;
            state = newState;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(0, 1).setDuration(500);
            anim.setInterpolator(Look.BOUNCE);
            anim.addUpdateListener(a -> { blend = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        long now = System.nanoTime();
        float dt = last == 0 ? 0 : Math.min(0.05f, (now - last) / 1e9f);
        last = now;
        boolean moving = state != IDLE && ValueAnimator.areAnimatorsEnabled();
        if (moving) angle += dt * (state == SENDING ? 2.2f : 0.35f);
        loud += ((state == LISTENING ? w.level : 0) - loud) * Math.min(1, dt * 14);

        float cx = getWidth() / 2f, cy = getHeight() / 2f, max = Math.min(cx, cy);
        path.rewind();
        for (int i = 0; i < POINTS; i++) {
            double t = 2 * Math.PI * i / POINTS;
            float r = lerp(radius(from, t), radius(state, t), blend) * max;
            float x = cx + (float) Math.cos(t + angle) * r, y = cy + (float) Math.sin(t + angle) * r;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        path.close();
        canvas.drawPath(path, fill);
        ink.setTextSize(size);
        float wide = ink.measureText(label), room = max * (state == SENDING ? 0.95f : 1.3f);
        if (wide > room) ink.setTextSize(size * room / wide); // stays inside a small shape
        canvas.drawText(label, cx, cy - (ink.ascent() + ink.descent()) / 2, ink);
        if (moving || loud > 0.01f) postInvalidateOnAnimation(); else last = 0;
    }

    private float radius(int s, double t) {
        float voice = s == LISTENING ? loud : 0;
        float d = DEPTH[s] * (1 + voice);
        return SIZE[s] * (1 - d + d * (float) Math.cos(PETALS[s] * t)) * (0.93f + 0.12f * voice);
    }
    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
}
