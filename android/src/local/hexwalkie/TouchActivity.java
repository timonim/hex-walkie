package local.hexwalkie;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** The main screen, for one thumb: read at the top, touch at the bottom. The side buttons dictate and take commands. */
public class TouchActivity extends Activity implements Live.Listener, PadView.Host, WindowBar.Host {
    static final String FIT = "fit";
    /** The one on screen, for the Volume Up button. Main thread only. */
    static TouchActivity front;

    // The key's number in touchpad.py.
    private static final int ESC = 0, TAB = 1, ENTER = 2, BACK = 3, LEFT = 4, RIGHT = 5, UP = 6, DOWN = 7, CTRL = 8, KEYS = 12;
    private static final String[] MOD_NAMES = {"Ctrl", "Shift", "Alt", "Super"};
    private static final int IDLE_MS = 5 * 60_000;

    private Walkie w;
    private Look look;
    private Live live;
    private ThumbFit fit;
    private FrameLayout frame;
    private LinearLayout info, controls, padRow, rowA, rowB;
    private View cover, fitting;
    private PadView pad;
    private RailView rail;
    private WindowBar bar;
    private TextView status, heard, state;
    private Look.Button warning, dark, more;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final boolean[] latched = new boolean[KEYS];
    private String problem = "Connecting…"; // null while connected
    private String kind; // of the focused window; null while unknown
    private String oldStatus, builtA, builtB; // status from before this screen opened; what the rows were built from
    private boolean second, blind, chord, chordUsed;
    private int touches;
    private WifiManager.WifiLock wifi;
    private final Runnable onChange = this::render;
    private final Runnable idle = () -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTurnScreenOn(true);
        w = Walkie.get(this);
        look = new Look(this);
        fit = ThumbFit.load(w.prefs);
        touches = w.prefs.getInt("touches", 0);
        wifi = getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "hexwalkie:pad");
        wifi.setReferenceCounted(false);

        frame = new FrameLayout(this);
        frame.setBackgroundColor(look.surface);
        frame.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout());
            info.setPadding(dp(20), i.top + dp(10), dp(20), dp(8));
            return WindowInsets.CONSUMED;
        });

        info = column();
        state = look.label(13, 600, look.dim);
        info.addView(state);
        status = look.label(15, 600, look.dim);
        info.addView(status, below(6, -2));
        heard = look.label(22, 500, look.onSurface);
        heard.setMaxLines(5);
        heard.setEllipsize(TextUtils.TruncateAt.END);
        heard.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        info.addView(heard, below(4, 0));
        ((LinearLayout.LayoutParams) heard.getLayoutParams()).weight = 1;
        info.setOnClickListener(v -> { if (blind) blind(false); });
        LinearLayout tools = new LinearLayout(this);
        dark = look.new Button("Dark", 14).corners(22, 8).colors(look.high, look.onSurface).tap(() -> blind(true));
        more = look.new Button("More", 14).corners(8, 22).colors(look.high, look.onSurface).tap(() -> startActivity(new Intent(this, MainActivity.class)));
        warning = look.new Button("", 14).colors(look.errorBox, look.onErrorBox);
        tools.addView(dark, new LinearLayout.LayoutParams(dp(76), -1));
        LinearLayout.LayoutParams next = new LinearLayout.LayoutParams(dp(76), -1);
        next.leftMargin = dp(3);
        tools.addView(more, next);
        LinearLayout.LayoutParams rest = new LinearLayout.LayoutParams(0, -1, 1);
        rest.leftMargin = rest.rightMargin = dp(8);
        tools.addView(warning, rest);
        info.addView(tools, below(6, dp(44)));

        controls = column();
        padRow = row();
        pad = new PadView(this, look, this);
        rail = new RailView(this, look, this::touches);
        controls.addView(padRow, below(0, 0));
        ((LinearLayout.LayoutParams) padRow.getLayoutParams()).weight = 1;
        bar = new WindowBar(this, look, this);
        controls.addView(bar, below(8, dp(52)));
        rowA = row();
        controls.addView(rowA, below(8, dp(50)));
        rowB = row();
        controls.addView(rowB, below(4, dp(56)));

        LinearLayout all = column();
        all.addView(info, new LinearLayout.LayoutParams(-1, 0, 1));
        all.addView(controls, new LinearLayout.LayoutParams(-1, 0));
        frame.addView(all);
        cover = new View(this); // takes no touches, so everything under it keeps working
        cover.setBackgroundColor(Color.BLACK);
        cover.setVisibility(View.GONE);
        frame.addView(cover);
        frame.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> { if (r - l != or - ol || bt - t != ob - ot) frame.post(this::arrange); });
        setContentView(frame);
        WindowInsetsController bars = getWindow().getInsetsController();
        bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        bars.hide(WindowInsets.Type.systemBars());
        if (!fit.measured && !w.prefs.getBoolean("fitSkipped", false) || getIntent().getBooleanExtra(FIT, false)) frame.post(this::measureThumb);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra(FIT, false)) measureThumb();
    }

    // ---- fitting the thumb ----

    /** Everything to touch goes below the highest point the thumb reached, and each row stays inside its circle. */
    private void arrange() {
        int width = frame.getWidth(), height = frame.getHeight();
        if (width == 0) return;
        float reach = fit.measured ? height - fit.top : height * 0.62f;
        int tall = (int) Finger.clamp(reach, dp(350), height - dp(150));
        controls.getLayoutParams().height = tall;
        controls.setPadding(0, 0, 0, dp(10));
        padRow.removeAllViews();
        LinearLayout.LayoutParams pads = new LinearLayout.LayoutParams(0, -1, 1), rails = new LinearLayout.LayoutParams(dp(46), -1);
        (fit.right ? rails : pads).leftMargin = fit.right ? dp(6) : 0;
        if (!fit.right) pads.leftMargin = dp(6);
        padRow.addView(fit.right ? pad : rail, fit.right ? pads : rails);
        padRow.addView(fit.right ? rail : pad, fit.right ? rails : pads);
        bar.dotsRight = !fit.right;
        bar.invalidate();
        int y = height - dp(10);
        for (View v : new View[] {rowB, rowA, bar, padRow}) {
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) v.getLayoutParams();
            int far = v == padRow ? dp(8) : dp(8) + (int) fit.farInset(y - p.height / 2f, width);
            p.leftMargin = fit.right ? far : dp(8);
            p.rightMargin = fit.right ? dp(8) : far;
            y -= p.height + p.topMargin;
        }
        ((LinearLayout) dark.getParent()).setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        ((LinearLayout) dark.getParent()).setGravity(fit.right ? Gravity.END : Gravity.START);
        LinearLayout tools = (LinearLayout) dark.getParent();
        tools.removeView(warning);
        tools.addView(warning, fit.right ? 0 : 2);
        frame.setSystemGestureExclusionRects(List.of(new android.graphics.Rect(0, 0, width, height))); // no "back" from the edges
        builtA = builtB = null;
        render();
        controls.requestLayout();
    }

    private void measureThumb() {
        if (fitting != null) frame.removeView(fitting);
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(look.surface);
        TextView title = look.label(26, 700, look.onSurface), body = look.label(16, 500, look.dim);
        title.setText("Fit to your thumb");
        body.setText("Hold the phone the way you normally do, in one hand. Without stretching, sweep your thumb in a big arc, from the side edge to the bottom.");
        LinearLayout words = column();
        words.setPadding(dp(24), dp(64), dp(24), 0);
        words.addView(title);
        words.addView(body, below(10, -2));
        LinearLayout buttons = row();
        Look.Button again = look.new Button("Skip", 16).corners(28, 8).colors(look.high, look.onSurface);
        Look.Button use = look.new Button("Use this", 16).corners(8, 28).colors(look.primary, look.onPrimary);
        buttons.addView(again, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
        p.leftMargin = dp(4);
        buttons.addView(use, p);
        use.setVisibility(View.GONE);
        ThumbFit[] found = new ThumbFit[1];
        again.tap(() -> { w.prefs.edit().putBoolean("fitSkipped", true).apply(); closeFitting(); });
        use.tap(() -> { found[0].save(w.prefs); fit = found[0]; closeFitting(); arrange(); });
        f.addView(new ThumbFit.Sweep(this, look, result -> {
            found[0] = result;
            use.setVisibility(result == null ? View.GONE : View.VISIBLE);
            title.setText(result == null ? "Try once more" : result.right ? "Right hand" : "Left hand");
            body.setText(result == null ? "Make it one long, curved sweep, as far as is comfortable."
                    : "Everything you touch will stay inside this arc. Sweep again to change it.");
        }));
        f.addView(words, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams low = new FrameLayout.LayoutParams(-1, dp(56), Gravity.BOTTOM);
        low.setMargins(dp(16), 0, dp(16), dp(16));
        f.addView(buttons, low);
        fitting = f;
        frame.addView(f);
    }
    private void closeFitting() { frame.removeView(fitting); fitting = null; }

    // ---- looking at the PC instead ----

    private void blind(boolean on) {
        blind = on;
        cover.setVisibility(on ? View.VISIBLE : View.GONE);
        rowA.setVisibility(on ? View.GONE : View.VISIBLE); // no keys to hit by accident, and a bigger pad
        rowB.setVisibility(on ? View.GONE : View.VISIBLE);
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.screenBrightness = on ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(p);
        if (on) {
            android.widget.Toast.makeText(this, "Pad and window bar still work. Tap the top to light up", android.widget.Toast.LENGTH_LONG).show();
            releaseModifiers();
        }
    }

    // ---- side buttons ----

    /** Volume Up while this screen is in front. Returns true if it was used with the thumb, so it isn't a volume tap. */
    boolean chord(boolean down) {
        chord = down;
        if (down) chordUsed = false;
        return chordUsed;
    }
    @Override public boolean chord() { return chord; }
    @Override public void chordUsed() { chordUsed = true; }

    // ---- what the fingers do ----

    @Override public void touches(byte[] m) { if (live != null) live.send(m); }
    @Override public void rightClick() { w.feel(WindowBar.HOLD); command("right click"); }
    @Override public void tapped() {
        w.cannotFix(); // the cursor may be elsewhere now
        if (touches < 40) w.prefs.edit().putInt("touches", ++touches).apply();
        pad.help = touches < 40;
    }
    @Override public void focus(String id) { if (live != null) live.focus(id); w.cannotFix(); }
    @Override public void workspace(int index) { if (live != null) live.workspace(index); w.cannotFix(); }
    @Override public void spread() { command("all windows"); }
    @Override public void feel(int what) { w.feel(what); }

    private void command(String text) {
        w.cannotFix();
        if (live != null) live.command(text);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) stayOn();
        return super.dispatchTouchEvent(e);
    }
    private void stayOn() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeCallbacks(idle);
        handler.postDelayed(idle, IDLE_MS);
    }

    // ---- keys ----

    private static final class Key {
        final String label;
        final float weight;
        int code = -1, style; // style: 0 plain, 1 main, 2 warning, 3 accent
        Runnable run;
        Key(String label, float weight) { this.label = label; this.weight = weight; }
        Key style(int s) { style = s; return this; }
    }
    private static Key key(String label, int code, float weight) { Key k = new Key(label, weight); k.code = code; return k; }
    private static Key act(String label, float weight, Runnable r) { Key k = new Key(label, weight); k.run = r; return k; }
    private Key say(String label, String command) { return act(label, 1, () -> command(command)); }

    /** The row above the main keys: whatever is most useful right now. Listed from the thumb outward. */
    private List<Key> usefulKeys() {
        List<Key> k = new ArrayList<>();
        if (w.asking()) {
            k.add(act(w.askLabel, 2.2f, () -> w.confirm()).style(2));
            k.add(act("Cancel", 1, () -> w.cancelAsk()));
        } else if (w.canFix()) {
            k.add(act("Send", 1.1f, () -> w.enter()).style(1));
            k.add(act(Walkie.isHebrew(w.fixLanguage) ? "In English" : "בעברית", 1.1f, () -> w.fix("other")).style(3));
            k.add(act("Remove", 1, () -> w.fix("remove")));
        } else if (second) {
            for (int i = 0; i < 4; i++) { Key m = key(MOD_NAMES[i], CTRL + i, 1); if (latched[CTRL + i]) m.style(3); k.add(m); }
            k.add(key("Tab", TAB, 1));
        } else if ("terminal".equals(kind)) {
            k.add(key("↑", UP, 1)); k.add(key("Tab", TAB, 1)); k.add(say("Ctrl C", "press control c")); k.add(say("Paste", "paste")); k.add(key("↓", DOWN, 1));
        } else if ("browser".equals(kind)) {
            k.add(say("Back", "go back")); k.add(say("Tab ›", "next tab")); k.add(say("‹ Tab", "previous tab")); k.add(say("New", "new tab")); k.add(say("Close", "close tab"));
        } else {
            k.add(say("Copy", "copy")); k.add(say("Paste", "paste")); k.add(say("Undo", "undo")); k.add(say("All", "select all")); k.add(key("Tab", TAB, 1));
        }
        return k;
    }

    private List<Key> mainKeys() {
        List<Key> k = new ArrayList<>();
        if (second) {
            int[] codes = fit.right ? new int[] {RIGHT, DOWN, UP, LEFT} : new int[] {LEFT, UP, DOWN, RIGHT}; // always ← ↑ ↓ → on screen
            String[] names = {"←", "→", "↑", "↓"};
            for (int c : codes) k.add(key(names[c - LEFT], c, 1));
        } else {
            k.add(key("Enter", ENTER, 1.7f).style(1));
            k.add(key("⌫", BACK, 1.1f));
            k.add(key("Esc", ESC, 1));
        }
        k.add(act(second ? "Keys" : "• • •", 0.9f, () -> { second = !second; if (!second) releaseModifiers(); render(); }).style(second ? 3 : 0));
        return k;
    }

    private String build(LinearLayout row, List<Key> keys, String built) {
        StringBuilder sb = new StringBuilder();
        for (Key k : keys) sb.append(k.label).append('/').append(k.code).append('/').append(k.style).append(',');
        if (sb.toString().equals(built)) return built;
        if (fit.right) Collections.reverse(keys);
        row.removeAllViews();
        for (int i = 0; i < keys.size(); i++) {
            Key k = keys.get(i);
            Look.Button b = look.new Button(k.label, k.label.length() > 6 ? 13 : 15);
            b.setPadding(dp(3), 0, dp(3), 0);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.corners(i == 0 ? 25 : 8, i == keys.size() - 1 ? 25 : 8);
            int[] back = {look.high, look.primary, look.errorBox, look.tertiaryBox}, ink = {look.onSurface, look.onPrimary, look.onErrorBox, look.onTertiaryBox};
            b.colors(back[k.style], ink[k.style]);
            if (k.run != null) b.tap(k.run);
            else if (k.code >= CTRL) b.tap(() -> { if (problem == null) latch(k.code, !latched[k.code]); });
            else hold(b, k.code);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, k.weight);
            if (i > 0) p.leftMargin = dp(3);
            row.addView(b, p);
        }
        return sb.toString();
    }

    /** Down while the thumb is down, so it repeats like a real key. */
    private void hold(Look.Button b, int code) {
        Look.hold(b, new Look.Hold() {
            @Override public void down() {
                b.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                if (live != null) live.key(code, true);
            }
            @Override public void up() {
                if (live != null) live.key(code, false);
                w.cannotFix();
                releaseModifiers();
            }
        });
    }
    private void latch(int code, boolean on) {
        latched[code] = on;
        if (live != null) live.key(code, on);
        render();
    }
    private void releaseModifiers() { for (int m = CTRL; m < KEYS; m++) if (latched[m]) latch(m, false); }

    // ---- connection ----

    @Override protected void onStart() {
        super.onStart();
        front = this;
        w.listener = onChange;
        w.forgetOldStatus();
        w.refresh();
        wifi.acquire();
        problem = "Connecting…";
        oldStatus = w.status;
        live = new Live(w, this);
        stayOn();
        render();
    }

    @Override protected void onStop() {
        super.onStop();
        if (front == this) front = null;
        if (w.listener == onChange) w.listener = null;
        wifi.release();
        live.close(); // the PC lets go of anything still pressed
        live = null;
        handler.removeCallbacks(idle);
        Arrays.fill(latched, false);
        chord = false;
        if (blind) blind(false);
        onStrip(null);
    }

    @Override public void onConnection(boolean connected, String why) {
        problem = connected ? null : why == null ? "PC not reachable. Trying again…" : why;
        Arrays.fill(latched, false); // the PC released them
        if (connected) {
            if (w.prefs.contains("speed")) live.speed(w.prefs.getInt("speed", 0));
            w.refresh();
        }
        render();
    }
    @Override public void onStrip(JSONObject s) {
        kind = s == null || s.isNull("kind") ? null : s.optString("kind");
        bar.show(s);
        render();
    }
    @Override public void onReply(JSONObject r) { w.commandReply(r); }
    @Override public void onError(String message) { w.tell(message); }

    private void render() {
        boolean on = problem == null;
        state.setText(on ? "Connected  ·  " + (w.language == null ? "–" : Walkie.AUTO.equals(w.language) ? "Auto language" : Walkie.isHebrew(w.language) ? "Hebrew" : "English") : problem);
        state.setTextColor(on ? look.dim : look.onErrorBox);
        if (w.recording()) oldStatus = null;
        boolean news = !w.status.equals(oldStatus);
        status.setText(news ? w.status : "");
        heard.setText(news && w.text != null ? w.text : "");
        int unsent = w.sending > 0 ? 0 : w.unsent().length;
        if (!ButtonService.running) warning.colors(look.errorBox, look.onErrorBox).tap(() -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))).setText("Side buttons off");
        else if (unsent > 0) warning.colors(look.secondaryBox, look.onSecondaryBox).tap(() -> w.retryUnsent()).setText("Paste " + unsent + " unsent");
        warning.setVisibility(!ButtonService.running || unsent > 0 ? View.VISIBLE : View.GONE);
        pad.enabled = on;
        pad.help = touches < 40;
        pad.invalidate();
        builtA = build(rowA, usefulKeys(), builtA);
        builtB = build(rowB, mainKeys(), builtB);
    }

    private int dp(float v) { return Math.round(look.dp(v)); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); l.setLayoutDirection(View.LAYOUT_DIRECTION_LTR); return l; }
    private LinearLayout.LayoutParams below(int gap, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, height);
        p.topMargin = dp(gap);
        return p;
    }
}
