package local.hexwalkie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import java.util.List;
import org.json.JSONObject;

/**
 * Every open app, above the thumb, while the Apps key is held. Small slides pick one: up for the next row, away from the
 * hand for the other column. The nearest one is where you were last. Back to the start chooses none. Takes no touches itself.
 */
final class AppGrid extends View {
    private static final int COLUMNS = 2;
    private static final float START_MM = 2.5f, BACK_MM = 1.8f, SIDE_MM = 5, ROW_MM = 5.5f, TALL_MM = 28, STICKY_MM = 0.8f;
    private final Look look;
    private final Finger finger;
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private List<JSONObject> apps; // nearest first; null while closed
    private boolean right;
    private float fromY;
    private int chosen;

    AppGrid(Context c, Look look) {
        super(c);
        this.look = look;
        finger = new Finger(c);
        setVisibility(GONE);
    }

    boolean isOpen() { return apps != null; }

    /** y: where the thumb is, on the screen. */
    void open(List<JSONObject> apps, boolean right, float y) {
        this.apps = apps;
        this.right = right;
        fromY = y;
        chosen = -1;
        setVisibility(VISIBLE);
        invalidate();
    }

    private int rows() { return (apps.size() + COLUMNS - 1) / COLUMNS; }

    /** dx, dy: pixels from where the thumb landed. True if another one is now chosen. */
    boolean move(float dx, float dy) {
        float out = (right ? -dx : dx) * finger.mmX, up = -dy * finger.mmY;
        int now;
        if (Math.hypot(out, up) < (chosen < 0 ? START_MM : BACK_MM)) now = -1;
        else {
            int column = chosen < 0 ? 0 : chosen % COLUMNS, row = chosen < 0 ? 0 : chosen / COLUMNS;
            column = cell(out / SIDE_MM, column, STICKY_MM / SIDE_MM, COLUMNS);
            float tall = Math.min(ROW_MM, TALL_MM / rows());
            row = cell(up / tall, row, STICKY_MM / tall, rows());
            now = Math.min(row * COLUMNS + column, apps.size() - 1);
        }
        if (now == chosen) return false;
        chosen = now;
        invalidate();
        return true;
    }
    /** The cell a place is in, keeping the one it was in until it is a little past the border. */
    private static int cell(float at, int was, float sticky, int n) {
        if (at > was - sticky && at < was + 1 + sticky) return was;
        return Math.max(0, Math.min(n - 1, (int) Math.floor(at)));
    }

    /** The chosen one, or null. */
    JSONObject close() {
        JSONObject o = apps == null || chosen < 0 ? null : apps.get(chosen);
        apps = null;
        setVisibility(GONE);
        return o;
    }

    @Override protected void onDraw(Canvas c) {
        if (apps == null) return;
        c.drawColor(look.surface & 0xffffff | 0xd9000000);
        float side = look.dp(12), gap = look.dp(6), top = look.dp(56), bottom = fromY - look.dp(52);
        float tall = Math.min(look.dp(66), (bottom - top + gap) / Math.max(1, rows())), wide = (getWidth() - 2 * side - gap) / COLUMNS;
        text.setTypeface(Look.weight(600));
        if (apps.isEmpty()) {
            text.setTextSize(look.dp(17));
            text.setColor(look.dim);
            c.drawText("No open apps", side + look.dp(8), bottom - look.dp(20), text);
        }
        for (int i = 0; i < apps.size(); i++) {
            JSONObject o = apps.get(i);
            boolean on = i == chosen, here = o.optBoolean("focused");
            int column = right ? COLUMNS - 1 - i % COLUMNS : i % COLUMNS;
            float x = side + column * (wide + gap), y = bottom - (i / COLUMNS + 1) * tall + gap, end = y + tall - gap, pad = look.dp(14);
            box.setColor(on ? look.primary : look.high);
            c.drawRoundRect(x, y, x + wide, end, look.dp(18), look.dp(18), box);
            String title = here ? "You are here" : o.optString("title");
            boolean two = !title.isEmpty() && tall > look.dp(50);
            float middle = (y + end) / 2;
            text.setTypeface(Look.weight(600));
            text.setTextSize(look.dp(16));
            text.setColor(on ? look.onPrimary : here ? look.dim : look.onSurface);
            float line = middle - (text.ascent() + text.descent()) / 2;
            c.drawText(fit(o.optString("name"), wide - 2 * pad), x + pad, two ? line - look.dp(9) : line, text);
            if (!two) continue;
            text.setTypeface(Look.weight(400));
            text.setTextSize(look.dp(12));
            text.setColor(on ? look.onPrimary : look.dim);
            c.drawText(fit(title, wide - 2 * pad), x + pad, middle + look.dp(17), text);
        }
    }
    private String fit(String s, float room) { return TextUtils.ellipsize(s, text, room, TextUtils.TruncateAt.END).toString(); }
}
