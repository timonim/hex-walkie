package local.hexwalkie;

import android.app.Activity;
import android.graphics.Insets;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Touchpad, the PC's windows in a row, and the keys that go with a mouse. Dictation and commands keep working. */
public class TouchActivity extends Activity implements Live.Listener {
    // Index = the key's number in touchpad.py. From CTRL on they latch: tap, then use, then they let go.
    private static final String[] KEYS = {"Esc", "Tab", "Enter", "⌫", "←", "→", "↑", "↓", "Ctrl", "Shift", "Alt", "Super"};
    private static final int CTRL = 8;
    private static final int[][] ROWS = {{0, 1, 4, 5, 6, 7}, {8, 9, 10, 11, 3, 2}};

    private Walkie w;
    private Look look;
    private Live live;
    private PadView pad;
    private TextView status;
    private Look.Button confirm;
    private HorizontalScrollView stripScroll;
    private LinearLayout strip, spacesRow;
    private final Look.Button[] keys = new Look.Button[KEYS.length];
    private final boolean[] latched = new boolean[KEYS.length];
    private String problem = "Connecting…"; // null while connected
    private String oldStatus; // from before this screen opened
    private String shape; // what the row was built from, apart from which one is focused
    private final List<View> cells = new ArrayList<>();
    private WifiManager.WifiLock wifi;
    private final Runnable onChange = this::render;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        w = Walkie.get(this);
        look = new Look(this);
        wifi = getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "hexwalkie:pad");
        wifi.setReferenceCounted(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(look.surface);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout());
            v.setPadding(dp(8), i.top + dp(6), dp(8), dp(10));
            return WindowInsets.CONSUMED;
        });

        LinearLayout top = row();
        top.addView(look.new Button("‹ Back", 15).colors(look.high, look.onSurface).tap(this::finish), new LinearLayout.LayoutParams(dp(88), -1));
        status = look.label(14, 500, look.dim);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(dp(12), 0, dp(4), 0);
        top.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        confirm = look.new Button("Confirm", 15).colors(look.errorBox, look.onErrorBox).tap(() -> w.confirm());
        top.addView(confirm, new LinearLayout.LayoutParams(dp(104), -1));
        root.addView(top, new LinearLayout.LayoutParams(-1, dp(44)));

        strip = row();
        stripScroll = new HorizontalScrollView(this);
        stripScroll.setHorizontalScrollBarEnabled(false);
        stripScroll.setFillViewport(true);
        stripScroll.addView(strip, new HorizontalScrollView.LayoutParams(-2, -1));
        spacesRow = row(); // stays put while the windows scroll
        spacesRow.setPadding(0, 0, dp(10), 0);
        LinearLayout line1 = row();
        line1.addView(spacesRow, new LinearLayout.LayoutParams(-2, -1));
        line1.addView(stripScroll, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(line1, below(8, dp(48)));

        pad = new PadView(this, look, m -> { if (live != null) live.send(m); });
        LinearLayout.LayoutParams fill = below(8, 0);
        fill.weight = 1;
        root.addView(pad, fill);

        for (int[] r : ROWS) {
            LinearLayout line = row();
            for (int i = 0; i < r.length; i++) {
                Look.Button k = key(r[i]);
                k.corners(i == 0 ? 24 : 8, i == r.length - 1 ? 24 : 8);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
                if (i > 0) p.leftMargin = dp(3);
                line.addView(k, p);
            }
            root.addView(line, below(r == ROWS[0] ? 8 : 3, dp(48)));
        }
        setContentView(root);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowInsetsController bars = getWindow().getInsetsController();
        bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        bars.hide(WindowInsets.Type.systemBars());
        onStrip(null);
    }

    private Look.Button key(int k) {
        Look.Button b = look.new Button(KEYS[k], 14);
        b.setPadding(0, 0, 0, 0);
        keys[k] = b;
        if (k >= CTRL) {
            b.tap(() -> { if (problem == null) latch(k, !latched[k]); });
        } else {
            Look.hold(b, new Look.Hold() {
                @Override public void down() { b.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); live.key(k, true); }
                @Override public void up() {
                    if (live != null) live.key(k, false);
                    for (int m = CTRL; m < KEYS.length; m++) if (latched[m]) latch(m, false);
                }
            });
        }
        return b;
    }

    private void latch(int k, boolean on) {
        latched[k] = on;
        if (live != null) live.key(k, on);
        render();
    }

    @Override protected void onStart() {
        super.onStart();
        w.listener = onChange;
        wifi.acquire();
        problem = "Connecting…";
        oldStatus = w.status;
        live = new Live(w, this);
        render();
    }

    @Override protected void onStop() {
        super.onStop();
        if (w.listener == onChange) w.listener = null;
        wifi.release();
        live.close(); // the PC lets go of anything still pressed
        live = null;
        java.util.Arrays.fill(latched, false);
        onStrip(null);
    }

    @Override public void onConnection(boolean connected, String why) {
        problem = connected ? null : why == null ? "PC not reachable. Trying again…" : why;
        java.util.Arrays.fill(latched, false); // the PC released them
        render();
    }

    @Override public void onError(String message) { status.setText(message); }

    @Override public void onStrip(JSONObject s) {
        JSONArray windows = s == null ? null : s.optJSONArray("windows"), spaces = s == null ? null : s.optJSONArray("workspaces");
        if (windows == null || spaces == null) {
            shape = null;
            spacesRow.removeAllViews();
            strip.removeAllViews();
            TextView t = look.label(15, 600, look.dim);
            t.setText("Windows –");
            t.setPadding(dp(12), 0, 0, 0);
            strip.addView(t);
            return;
        }
        StringBuilder now = new StringBuilder();
        for (int i = 0; i < spaces.length(); i++) now.append(spaces.optJSONObject(i).optInt("index")).append(',');
        int widest = 1;
        for (int i = 0; i < windows.length(); i++) {
            JSONObject o = windows.optJSONObject(i);
            now.append(o.optString("id")).append(o.optString("name")).append(o.optInt("w")).append(',');
            widest = Math.max(widest, o.optInt("w"));
        }
        if (!now.toString().equals(shape)) {
            shape = now.toString();
            spacesRow.removeAllViews();
            strip.removeAllViews();
            cells.clear();
            for (int i = 0; i < spaces.length(); i++) {
                int index = spaces.optJSONObject(i).optInt("index");
                cell(spacesRow, String.valueOf(index), 44, i == 0, i == spaces.length() - 1, () -> live.workspace(index));
            }
            for (int i = 0; i < windows.length(); i++) {
                JSONObject o = windows.optJSONObject(i);
                String id = o.optString("id");
                cell(strip, o.optString("name"), Math.max(76, 116 * o.optInt("w") / widest), i == 0, i == windows.length() - 1, () -> live.focus(id));
            }
            if (windows.length() == 0) {
                TextView t = look.label(14, 500, look.dim);
                t.setText("No windows here");
                t.setPadding(dp(14), 0, 0, 0);
                strip.addView(t);
            }
        }
        for (int i = 0; i < cells.size(); i++) {
            boolean space = i < spaces.length();
            boolean on = (space ? spaces.optJSONObject(i) : windows.optJSONObject(i - spaces.length())).optBoolean("focused");
            Look.Button b = (Look.Button) cells.get(i);
            b.colors(on ? space ? look.tertiaryBox : look.primary : look.high, on ? space ? look.onTertiaryBox : look.onPrimary : look.onSurface).selected(on);
            if (on && !space) b.post(() -> stripScroll.smoothScrollTo(b.getLeft() - (stripScroll.getWidth() - b.getWidth()) / 2, 0));
        }
    }

    private void cell(LinearLayout row, String name, int width, boolean first, boolean last, Runnable tap) {
        Look.Button b = look.new Button(name, 14).corners(first ? 24 : 8, last ? 24 : 8).tap(() -> { if (live != null) tap.run(); });
        b.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(width), -1);
        p.leftMargin = first ? 0 : dp(3);
        row.addView(b, p);
        cells.add(b);
    }

    private void render() {
        boolean on = problem == null;
        pad.connected(on);
        status.setText(!on ? problem : w.asking() ? w.askLabel + "?" : !w.status.equals(oldStatus) ? w.status : "Connected");
        if (w.recording()) oldStatus = null;
        confirm.setVisibility(on && w.asking() ? View.VISIBLE : View.GONE);
        for (int k = 0; k < KEYS.length; k++)
            keys[k].colors(latched[k] ? look.tertiary : k == 2 ? look.primaryBox : look.high,
                    latched[k] ? look.onTertiary : k == 2 ? look.onPrimaryBox : look.onSurface).selected(latched[k]);
    }

    private int dp(float v) { return Math.round(look.dp(v)); }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private LinearLayout.LayoutParams below(int gap, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, height);
        p.topMargin = dp(gap);
        return p;
    }
}
