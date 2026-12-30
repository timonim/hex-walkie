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
import java.util.List;
import org.json.JSONObject;

/** The main screen, for one thumb: read at the top, touch on arcs around its joint. The side buttons dictate and take commands. */
public class TouchActivity extends Activity implements Live.Listener, PadView.Host, WindowBar.Host {
    static final String FIT = "fit";
    /** The one on screen, for the Volume Up button. Main thread only. */
    static TouchActivity front;

    // The key's number in touchpad.py.
    private static final int ESC = 0, TAB = 1, ENTER = 2, BACK = 3, LEFT = 4, RIGHT = 5, UP = 6, DOWN = 7, CTRL = 8, SHIFT = 9, KEYS = 12;
    private static final String[] MOD_NAMES = {"Ctrl", "Shift", "Alt", "Super"};
    private static final int IDLE_MS = 5 * 60_000;

    private Walkie w;
    private Look look;
    private Live live;
    private ThumbFit fit;
    private FrameLayout frame;
    private LinearLayout info;
    private KeyArc extra, main; // extra shows only when there is something to ask or offer
    private Fan fan;
    private View cover, fitting;
    private PadView pad;
    private RailView rail;
    private WindowBar bar;
    private Pie pie;
    private String pieWindow; // the one the pie is about; null means the focused one
    private TextView status, heard, state, hint;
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
        hint = look.label(15, 500, look.dim);
        hint.setText("Tap: click. Tap, then hold: drag.\nHold still: right click, or slide to an action.\nVolume Up and slide: move the windows.");
        hint.setLineSpacing(dp(4), 1);
        info.addView(hint, below(4, -2));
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

        View palm = new View(this); // the palm may rest on the screen without blocking the thumb
        palm.setOnTouchListener((v, e) -> true);
        frame.addView(palm);
        frame.addView(info, new FrameLayout.LayoutParams(-1, dp(150)));
        pad = new PadView(this, look, this);
        rail = new RailView(this, look, this::touches, this);
        bar = new WindowBar(this, look, this);
        extra = new KeyArc(this, look);
        main = new KeyArc(this, look);
        for (View v : new View[] {pad, rail, bar, extra, main}) frame.addView(v);
        cover = new View(this); // takes no touches, so everything under it keeps working
        cover.setBackgroundColor(Color.BLACK);
        cover.setVisibility(View.GONE);
        frame.addView(cover);
        pie = new Pie(this, look);
        frame.addView(pie);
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

    /** From the thumb's reach inward: the windows, the pad with the scroll strip at the side, the keys, and nothing by the palm. */
    private void arrange() {
        int width = frame.getWidth(), height = frame.getHeight();
        if (width == 0) return;
        fan = Fan.of(fit, width, height, look.dp(1));
        info.getLayoutParams().height = (int) (fan.cy - fan.reach) - dp(8);
        bar.place(fan, fan.reach - dp(46), fan.reach);
        float deep = fan.reach - fan.near;
        float r = fan.near + Math.max(dp(10), Math.min(deep * 0.3f, deep - dp(172))); // at least 70 dp for the pad
        main.place(fan, r, r + dp(50));
        extra.place(fan, r + dp(53), r + dp(99));
        LinearLayout tools = (LinearLayout) dark.getParent();
        tools.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        tools.setGravity(fit.right ? Gravity.END : Gravity.START);
        tools.removeView(warning);
        tools.addView(warning, fit.right ? 0 : 2);
        frame.setSystemGestureExclusionRects(List.of(new android.graphics.Rect(0, 0, width, height))); // no "back" from the edges
        builtA = builtB = null;
        render();
        info.requestLayout();
    }

    /** The pad takes what the keys leave. */
    private void placePad() {
        if (fan == null) return;
        float in = (blind ? main.r0 : extra.getVisibility() == View.VISIBLE ? extra.r1 : main.r1) + dp(3), out = fan.reach - dp(49);
        float[] a = fan.span(in, out);
        float strip = Fan.degrees(dp(46), (in + out) / 2), gap = Fan.degrees(dp(3), (in + out) / 2);
        rail.place(fan, in, out, a[0], a[0] + strip);
        pad.place(fan, in, out, a[0] + strip + gap, a[1]);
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
        main.setVisibility(on ? View.GONE : View.VISIBLE); // no keys to hit by accident, and a bigger pad
        render();
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.screenBrightness = on ? 0.01f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(p);
        if (on) {
            android.widget.Toast.makeText(this, "Pad, scroll strip and windows still work. For light, hold the scroll strip and slide inward", android.widget.Toast.LENGTH_LONG).show();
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
    @Override public void tapped() {
        w.cannotFix(); // the cursor may be elsewhere now
        if (touches < 40) w.prefs.edit().putInt("touches", ++touches).apply();
        if (touches == 40) render();
    }
    @Override public void focus(String id) { if (live != null) live.focus(id); w.cannotFix(); }
    @Override public void workspace(int index) { if (live != null) live.workspace(index); w.cannotFix(); }
    @Override public void feel(int what) { w.feel(what); }

    // ---- hold, then slide ----

    /** What the phone does itself; anything else in a slice is a command for the PC. */
    private static final String DARK = "@dark", MORE = "@more", LANGUAGE = "@language";
    private static Pie.Slice slice(String label, String command) { return new Pie.Slice(label, command); }
    /** Clockwise from the right. Copy and Paste, back and forward, and new and close keep their directions everywhere. */
    private Pie.Slice[] appSlices() {
        Pie.Slice copy = slice("Copy", "copy"), paste = slice("Paste", "paste"), line = slice("Copy line", "copy this line");
        if ("browser".equals(kind)) return new Pie.Slice[] {slice("Forward", "go forward"), slice("Refresh", "refresh"), slice("Close tab", "close tab"),
                slice("Reopen tab", "reopen tab"), slice("Back", "go back"), copy, slice("New tab", "new tab"), paste};
        if ("terminal".equals(kind)) return new Pie.Slice[] {slice("Next tab", "next tab"), slice("Ctrl C", "press control c"), slice("Close tab", "close tab"),
                line, slice("Previous tab", "previous tab"), copy, slice("New tab", "new tab"), paste};
        if ("other".equals(kind)) return new Pie.Slice[] {slice("Redo", "redo"), slice("Save", "save"), slice("Cut", "cut"),
                line, slice("Undo", "undo"), copy, slice("Select all", "select all"), paste};
        return new Pie.Slice[8]; // no window has the focus, or it isn't known
    }

    @Override public boolean pieOpen(View from, float x, float y) {
        if (problem != null && from != main) return false;
        pieWindow = null;
        if (from == bar) {
            JSONObject on = bar.held();
            Pie.Slice all = slice("All windows", "all windows");
            if (on == null) pie.open(null, all, new Pie.Slice[8], x, y);
            else {
                if (!on.optBoolean("focused")) pieWindow = on.optString("id");
                pie.open(on.optString("name"), all, new Pie.Slice[] {slice("Move right", "move window right"), slice("Full screen", "full screen"),
                        slice("Workspace down", "move window to previous workspace"), slice("Close", "close window"), slice("Move left", "move window left"),
                        slice("Narrower", "make window narrower"), slice("Workspace up", "move window to next workspace"), slice("Wider", "make window wider")}, x, y);
            }
        } else if (from == rail) {
            Pie.Slice[] ends = new Pie.Slice[8];
            ends[2] = slice("Bottom", "scroll to bottom");
            ends[6] = slice("Top", "scroll to top");
            ends[fit.right ? 4 : 0] = slice(blind ? "Light" : "Dark", DARK);
            pie.open(null, null, ends, x, y);
        } else if (from == main) {
            pie.open(null, null, new Pie.Slice[] {slice("Language", LANGUAGE), null, null, null, // the edge of the screen is there
                    slice("More", MORE), slice("Launcher", "launcher"), slice("Dark", DARK), slice("Screenshot", "screenshot")}, x, y);
        } else pie.open(null, slice("Right click", "right click"), appSlices(), x, y);
        w.feel(WindowBar.HOLD);
        return true;
    }
    @Override public void pieMove(float x, float y) { if (pie.isOpen() && pie.move(x, y)) w.feel(WindowBar.TICK); }
    @Override public void pieEnd(boolean act) {
        Pie.Slice s = pie.close();
        if (!act || s == null) return;
        switch (s.command) {
            case DARK: blind(!blind); return;
            case MORE: startActivity(new Intent(this, MainActivity.class)); return;
            case LANGUAGE: w.toggleLanguage(); return;
            default:
        }
        if (problem != null) { w.tell("The PC isn't connected. Nothing was done"); return; }
        if (pieWindow != null && !s.command.equals("all windows")) focus(pieWindow); // the PC does these in order
        command(s.command);
    }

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

    /** Down while the thumb is down, so it repeats like a real key. */
    private KeyArc.Key key(String label, int code, float weight) {
        KeyArc.Key k = new KeyArc.Key(label, weight, code);
        k.press = new KeyArc.Press() {
            @Override public void down(float x, float y) { if (live != null) live.key(code, true); }
            @Override public void up(boolean cancelled) { if (live != null) live.key(code, false); typed(); }
        };
        return k;
    }
    private KeyArc.Key act(String label, float weight, Runnable r) {
        KeyArc.Key k = new KeyArc.Key(label, weight, -1);
        k.press = new KeyArc.Press() {
            private boolean off;
            @Override public void down(float x, float y) { off = false; }
            @Override public void move(float dx, float dy) { if (Math.hypot(dx, dy) > 30) off = true; }
            @Override public void up(boolean cancelled) { if (!cancelled && !off) r.run(); }
        };
        return k;
    }

    /** A second arc, only while it is needed: a question, a dictation to change, or the second page. From the thumb outward. */
    private List<KeyArc.Key> extraKeys() {
        List<KeyArc.Key> k = new ArrayList<>();
        if (w.asking()) {
            k.add(act(w.askLabel, 2.2f, () -> w.confirm()).style(2));
            k.add(act("Cancel", 1, () -> w.cancelAsk()));
        } else if (w.canFix()) {
            k.add(act("Send", 1.1f, () -> w.enter()).style(1));
            k.add(act(Walkie.isHebrew(w.fixLanguage) ? "In English" : "בעברית", 1.1f, () -> w.fix("other")).style(3));
            k.add(act("Remove", 1, () -> w.fix("remove")));
        } else if (second) {
            for (int i = 0; i < 4; i++) {
                int code = CTRL + i;
                k.add(act(MOD_NAMES[i], 1, () -> { if (problem == null) latch(code, !latched[code]); }).style(latched[code] ? 3 : 0));
            }
            k.add(key("Tab", TAB, 1));
        }
        return k;
    }

    private List<KeyArc.Key> mainKeys() {
        List<KeyArc.Key> k = new ArrayList<>();
        if (second) {
            int[] codes = fit.right ? new int[] {RIGHT, DOWN, UP, LEFT} : new int[] {LEFT, UP, DOWN, RIGHT}; // always ← ↑ ↓ → on screen
            String[] names = {"←", "→", "↑", "↓"};
            for (int c : codes) k.add(key(names[c - LEFT], c, 1));
        } else {
            k.add(enterKey());
            k.add(backKey());
            k.add(key("Esc", ESC, 1));
        }
        k.add(moreKey());
        return k;
    }

    /** Tap for the second page, slide to move the text cursor, hold for a menu. */
    private KeyArc.Key moreKey() {
        KeyArc.Key k = new KeyArc.Key(second ? "Keys" : "• • •", 0.9f, -1).style(second ? 3 : 0);
        k.press = new KeyArc.Press() {
            private float x0, y0, x, y;
            private boolean sliding, menu;
            private final Runnable held = () -> menu = pieOpen(main, x0, y0);
            @Override public void down(float px, float py) { x0 = px; y0 = py; x = y = 0; sliding = menu = false; handler.postDelayed(held, 420); }
            @Override public void move(float dx, float dy) {
                if (menu) { pieMove(x0 + dp(dx), y0 + dp(dy)); return; }
                if (!sliding && Math.hypot(dx, dy) < 10) return;
                sliding = true;
                handler.removeCallbacks(held);
                for (; Math.abs(dx - x) >= 13; x += 13 * Math.signum(dx - x)) step(dx > x ? RIGHT : LEFT);
                for (; Math.abs(dy - y) >= 22; y += 22 * Math.signum(dy - y)) step(dy > y ? DOWN : UP);
            }
            private void step(int code) { press(code); w.feel(WindowBar.TICK); }
            @Override public void up(boolean cancelled) {
                handler.removeCallbacks(held);
                if (menu) pieEnd(!cancelled);
                else if (sliding) typed();
                else if (!cancelled) { second = !second; if (!second) releaseModifiers(); render(); }
            }
        };
        return k;
    }

    private String build(KeyArc arc, List<KeyArc.Key> keys, String built) {
        StringBuilder sb = new StringBuilder();
        for (KeyArc.Key k : keys) sb.append(k.label).append('/').append(k.code).append('/').append(k.style).append(',');
        if (!sb.toString().equals(built)) arc.set(keys);
        return sb.toString();
    }

    private void press(int code) {
        if (live != null) { live.key(code, true); live.key(code, false); }
    }
    private void typed() { w.cannotFix(); releaseModifiers(); }

    /** Goes on release, because sliding up first makes it a new line instead. */
    private KeyArc.Key enterKey() {
        KeyArc.Key k = new KeyArc.Key("Enter", 1.5f, ENTER).style(1);
        k.press = new KeyArc.Press() {
            private boolean line;
            @Override public void down(float x, float y) { line = false; }
            @Override public void move(float dx, float dy) {
                if (line == dy < -28) return;
                line = !line;
                k.label = line ? "New line" : "Enter";
                w.feel(WindowBar.TICK);
            }
            @Override public void up(boolean cancelled) {
                k.label = "Enter";
                if (cancelled) return;
                boolean shift = line && !latched[SHIFT] && live != null;
                if (shift) live.key(SHIFT, true);
                press(ENTER);
                if (shift) live.key(SHIFT, false);
                typed();
            }
        };
        return k;
    }

    /** Tap for one letter, hold to repeat, slide left for whole words: one more for each step. */
    private KeyArc.Key backKey() {
        KeyArc.Key k = new KeyArc.Key("⌫", 1, BACK);
        k.press = new KeyArc.Press() {
            private int words;
            private boolean sliding, repeating;
            private final Runnable repeat = () -> { repeating = true; if (live != null) live.key(BACK, true); };
            @Override public void down(float x, float y) { words = 0; sliding = repeating = false; handler.postDelayed(repeat, 280); }
            @Override public void move(float dx, float dy) {
                if (repeating) return;
                if (dx < -8 && !sliding) { sliding = true; handler.removeCallbacks(repeat); }
                while (-dx > 24 * (words + 1)) { words++; w.feel(WindowBar.TICK); command("delete word"); }
            }
            @Override public void up(boolean cancelled) {
                handler.removeCallbacks(repeat);
                if (repeating) { if (live != null) live.key(BACK, false); }
                else if (!sliding && !cancelled) press(BACK);
                typed();
            }
        };
        return k;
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
        pie.close();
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
        hint.setVisibility(on && touches < 40 && !news ? View.VISIBLE : View.GONE);
        List<KeyArc.Key> more = extraKeys();
        extra.setVisibility(more.isEmpty() || blind ? View.GONE : View.VISIBLE);
        builtA = build(extra, more, builtA);
        builtB = build(main, mainKeys(), builtB);
        placePad();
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
