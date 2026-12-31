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
import org.json.JSONArray;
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
    private Words words;
    private KeyArc ring; // around the pad: what is rarely needed, and what is so now
    private KeyArc extra, main; // extra shows only when there is something to ask or offer
    private Fan fan;
    private View cover, fitting;
    private PadView pad;
    private RailView rail;
    private TalkPad talk;
    private WindowBar bar;
    private Pie pie;
    private AppGrid grid;
    private String pieWindow; // the one the pie is about; null means the focused one
    private static final String HINT = "Hold Talk and speak.\nTap, then touch and move: drag.\nHold Apps, then slide: any open app.\nTwo keys are yours to set up:\nMore, then Your keys.";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final boolean[] latched = new boolean[KEYS];
    private String problem = "Connecting…"; // null while connected
    private JSONArray windows = new JSONArray(); // on the PC's workspace, left to right
    private JSONArray everywhere = new JSONArray(); // on every workspace
    private final List<String> recent = new ArrayList<>(); // ids of windows, the last one used first
    private String kind; // of the focused window; null while unknown
    private String oldStatus, builtA, builtB, builtRing; // status from before this screen opened; what the rows were built from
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

        try {
            String s = w.prefs.getString("keys", null); // as last told, until the PC says again
            yours = s == null ? null : new JSONObject(s);
        } catch (org.json.JSONException e) { yours = null; }

        frame = new FrameLayout(this);
        frame.setBackgroundColor(look.surface);
        frame.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout());
            words.cutout(i.top);
            return WindowInsets.CONSUMED;
        });

        pad = new PadView(this, look, this);
        // Over the pad, so that a palm touching beside it blocks nothing and never counts as the pad's second finger.
        View palm = new View(this);
        palm.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() != MotionEvent.ACTION_DOWN) return true;
            if (!pad.mine(e)) return true;
            if (talkDown) cancelTalk(); // the thumb is on the pad, so that was the palm
            return false;
        });
        frame.addView(pad);
        frame.addView(palm);
        words = new Words(this, look, w);
        words.setOnTouchListener((v, e) -> { // only a way back from the dark; otherwise it is for reading
            if (!blind || !words.covers(e.getX(), e.getY())) return false;
            if (e.getActionMasked() == MotionEvent.ACTION_UP) blind(false);
            return true;
        });
        frame.addView(words);
        rail = new RailView(this, look, this::touches, this);
        bar = new WindowBar(this, look, this);
        extra = new KeyArc(this, look);
        main = new KeyArc(this, look);
        ring = new KeyArc(this, look);
        talk = new TalkPad(this, look, w);
        talk.setOnTouchListener(this::talkTouch);
        for (View v : new View[] {talk, rail, bar, ring, extra, main}) frame.addView(v);
        bar.setVisibility(View.GONE);
        cover = new View(this); // takes no touches, so everything under it keeps working
        cover.setBackgroundColor(Color.BLACK);
        cover.setVisibility(View.GONE);
        frame.addView(cover);
        pie = new Pie(this, look);
        frame.addView(pie);
        grid = new AppGrid(this, look);
        frame.addView(grid);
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

    /** From outside inward: the pad with the scroll strip at the side, the keys, and nothing by the palm. In the dark the keys are gone, so the windows get an arc outside the pad. */
    private void arrange() {
        int width = frame.getWidth(), height = frame.getHeight();
        if (width == 0) return;
        fan = Fan.of(fit, width, height, look.dp(1));
        float out = fan.reach + dp(Fan.BAR_DP + 3);
        ring.place(fan, out, out + dp(44));
        words.place(fan, out + dp(47));
        bar.place(fan, fan.reach + dp(3), fan.reach + dp(Fan.BAR_DP));
        float deep = fan.reach - fan.near;
        float r = fan.near + Math.max(dp(10), Math.min(deep * 0.28f, deep - dp(163))); // at least 110 dp for the pad
        main.place(fan, r, r + dp(50));
        extra.place(fan, r + dp(53), r + dp(99));
        float[] h = fan.hollow(r);
        float big = Math.min(h[2], dp(60));
        talk.setVisibility(big < dp(24) ? View.GONE : View.VISIBLE);
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(Math.round(2 * big), Math.round(2 * big), Gravity.TOP | Gravity.LEFT);
        at.leftMargin = Math.round(h[0] - big);
        at.topMargin = Math.round(h[1] - big);
        talk.setLayoutParams(at);
        frame.setSystemGestureExclusionRects(List.of(new android.graphics.Rect(0, 0, width, height))); // no "back" from the edges
        builtA = builtB = builtRing = null;
        render();
        unfold();
    }

    /** Everything opens out from the thumb's joint, once, when the screen is first shown. */
    private void unfold() {
        if (unfolded) return;
        unfolded = true;
        View[] outward = {talk, main, pad, rail, ring, words};
        for (int i = 0; i < outward.length; i++) {
            View v = outward[i];
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) v.getLayoutParams();
            v.setPivotX(fan.cx - p.leftMargin);
            v.setPivotY(fan.cy - p.topMargin);
            v.setScaleX(0.86f);
            v.setScaleY(0.86f);
            v.setAlpha(0);
            v.animate().scaleX(1).scaleY(1).setStartDelay(i * 35).setDuration(420).setInterpolator(Look.BOUNCE).start();
            android.animation.ObjectAnimator show = android.animation.ObjectAnimator.ofFloat(v, View.ALPHA, 0, 1).setDuration(160);
            show.setStartDelay(i * 35);
            show.start();
        }
    }
    private boolean unfolded;

    /** The pad takes what the keys leave. */
    private void placePad() {
        if (fan == null) return;
        float in = (blind ? main.r0 : extra.getVisibility() == View.VISIBLE ? extra.r1 : main.r1) + dp(3), out = fan.reach + (blind ? 0 : dp(Fan.BAR_DP));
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
        bar.setVisibility(on ? View.VISIBLE : View.GONE);
        ring.setVisibility(on ? View.GONE : View.VISIBLE);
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

    // ---- the talk button, by the thumb's joint ----

    private static final int BRUSH_MS = 100; // shorter touches there change nothing at all
    private boolean talkDown, talking;
    private long talkAt;
    private final Runnable talkStart = () -> { talkAt = android.os.SystemClock.uptimeMillis(); talking = w.start(false); };

    private boolean talkTouch(View v, MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            float half = v.getWidth() / 2f;
            if (Math.hypot(e.getX() - half, e.getY() - half) > half) return false;
            if (pad.touched()) return true; // the palm, while the thumb is on the pad
            talkDown = true;
            handler.postDelayed(talkStart, BRUSH_MS);
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) endTalk();
        return true;
    }
    private void endTalk() {
        if (!talkDown) return;
        talkDown = false;
        handler.removeCallbacks(talkStart);
        if (talking && android.os.SystemClock.uptimeMillis() - talkAt >= Walkie.HOLD_MS) w.stop();
        else {
            if (talking) w.discard();
            if (talking || !w.recording()) w.note("Hold Talk while you speak");
        }
        talking = false;
    }
    private void cancelTalk() {
        talkDown = false;
        handler.removeCallbacks(talkStart);
        if (talking) { w.discard(); w.tell("Dictation dropped: the pad was touched"); }
        talking = false;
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

    private void windowPie(JSONObject on, float x, float y) {
        Pie.Slice all = slice("All windows", "all windows");
        if (on == null) { pie.open(null, all, new Pie.Slice[8], x, y); return; }
        if (!on.optBoolean("focused")) pieWindow = on.optString("id");
        pie.open(on.optString("name"), all, new Pie.Slice[] {slice("Move right", "move window right"), slice("Full screen", "full screen"),
                slice("Workspace down", "move window to previous workspace"), slice("Close", "close window"), slice("Move left", "move window left"),
                slice("Narrower", "make window narrower"), slice("Workspace up", "move window to next workspace"), slice("Wider", "make window wider")}, x, y);
    }

    @Override public boolean pieOpen(View from, float x, float y) {
        if (problem != null && from != main) return false;
        pieWindow = null;
        if (from == null) {
            Pie.Slice[] chat = new Pie.Slice[8];
            chat[6] = slice("New chat", "new chat");
            chat[fit.right ? 5 : 7] = slice("Box is here", "chat box is here");
            pie.open("Chat", null, chat, x, y);
        } else if (from == bar) {
            windowPie(bar.held(), x, y);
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
            k.add(key("Esc", ESC, 1));
            k.add(windowKey("Window", 1.3f));
        }
        return k;
    }

    /** Around the pad. The window in front, where a dictation will go, and the language say what is true now, or a dash. */
    private List<KeyArc.Key> ringKeys() {
        List<KeyArc.Key> k = new ArrayList<>();
        k.add(act("More", 1, () -> startActivity(new Intent(this, MainActivity.class))));
        k.add(act("Dark", 1, () -> blind(true)));
        int unsent = w.sending > 0 ? 0 : w.unsent().length;
        if (!ButtonService.running) k.add(act("Side buttons off", 2.1f, () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))).style(2));
        else if (unsent > 0) k.add(act("Paste " + unsent + " unsent", 2.1f, () -> w.retryUnsent()).style(3));
        String name = "–";
        for (int i = 0; problem == null && i < windows.length(); i++)
            if (windows.optJSONObject(i).optBoolean("focused")) name = windows.optJSONObject(i).optString("name", "–");
        k.add(windowKey(name, 2.6f));
        String mode = problem != null || w.language == null ? "–" : Walkie.AUTO.equals(w.language) ? "Auto" : Walkie.isHebrew(w.language) ? "Hebrew" : "English";
        k.add(act(mode, 1.1f, () -> w.toggleLanguage()));
        return k;
    }

    private List<KeyArc.Key> mainKeys() {
        List<KeyArc.Key> k = new ArrayList<>();
        if (second) {
            int[] codes = fit.right ? new int[] {RIGHT, DOWN, UP, LEFT} : new int[] {LEFT, UP, DOWN, RIGHT}; // always ← ↑ ↓ → on screen
            String[] names = {"←", "→", "↑", "↓"};
            for (int c : codes) k.add(key(names[c - LEFT], c, 1));
            k.add(chatKey());
        } else {
            k.add(enterKey());
            k.add(backKey());
            k.add(appsKey());
            k.add(appKey());
            k.add(goKey());
        }
        k.add(moreKey());
        return k;
    }

    /** Tap for the second page, slide to move the text cursor, hold for a menu. */
    private KeyArc.Key moreKey() {
        KeyArc.Key k = new KeyArc.Key(second ? "Keys" : "• • •", 0.85f, -1).style(second ? 3 : 0);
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

    /** Hold or slide to see every open app and slide to one, tap for the one before this. */
    private KeyArc.Key appsKey() {
        KeyArc.Key k = new KeyArc.Key("Apps", 1.05f, -3);
        k.press = new KeyArc.Press() {
            private float y0;
            private final Runnable held = this::show;
            private void show() {
                handler.removeCallbacks(held);
                if (problem != null) return;
                grid.open(apps(), fit.right, y0);
                w.feel(WindowBar.HOLD);
            }
            private boolean off; // it slid, so it isn't a tap
            @Override public void down(float x, float y) { y0 = y; off = false; handler.postDelayed(held, 200); }
            @Override public void move(float dx, float dy) {
                if (!off && Math.hypot(dx, dy) > 10) { off = true; if (!grid.isOpen()) show(); }
                if (grid.isOpen() && grid.move(look.dp(dx), look.dp(dy))) w.feel(WindowBar.TICK);
            }
            @Override public void up(boolean cancelled) {
                handler.removeCallbacks(held);
                boolean shown = grid.isOpen();
                JSONObject to = grid.close();
                if (cancelled || problem != null) return;
                if (!shown && !off) {
                    List<JSONObject> all = apps();
                    to = all.isEmpty() ? null : all.get(0);
                    if (to == null || to.optBoolean("focused")) { w.feel(WindowBar.END); return; }
                }
                if (to != null && !to.optBoolean("focused")) focus(to.optString("id"));
            }
        };
        return k;
    }

    /** All open windows: the last used first, the one in front at the end. */
    private List<JSONObject> apps() {
        List<JSONObject> l = new ArrayList<>();
        for (int i = 0; i < everywhere.length(); i++) l.add(everywhere.optJSONObject(i));
        l.sort(java.util.Comparator.comparingInt(o -> {
            int at = recent.indexOf(o.optString("id"));
            return o.optBoolean("focused") ? Integer.MAX_VALUE : at < 0 ? recent.size() : at;
        }));
        return l;
    }

    /** Opens the menu for the window in front as soon as it is touched. */
    private KeyArc.Key windowKey(String label, float weight) {
        KeyArc.Key k = new KeyArc.Key(label, weight, -4);
        k.press = new KeyArc.Press() {
            private float x0, y0;
            @Override public void down(float x, float y) {
                x0 = x;
                y0 = y;
                if (problem != null) return;
                JSONObject on = null;
                for (int i = 0; i < windows.length(); i++) if (windows.optJSONObject(i).optBoolean("focused")) on = windows.optJSONObject(i);
                pieWindow = null;
                windowPie(on, x, y);
            }
            @Override public void move(float dx, float dy) { pieMove(x0 + look.dp(dx), y0 + look.dp(dy)); }
            @Override public void up(boolean cancelled) { if (pie.isOpen()) pieEnd(!cancelled); }
        };
        return k;
    }

    private JSONObject yours; // the names of the app key and the message key; null while unknown

    @Override public void onKeys(JSONObject k) {
        yours = k;
        w.prefs.edit().putString("keys", k == null ? null : k.toString()).apply();
        render();
    }
    private String yours(String what) { return yours == null ? "–" : yours.optString(what, "–"); }
    private boolean can(String what) {
        JSONArray a = yours == null ? null : yours.optJSONArray("can");
        for (int i = 0; a != null && i < a.length(); i++) if (what.equals(a.optString(i))) return true;
        return false;
    }

    /** Always the same app, whatever is in front: tap to go there, slide up or down through its chats, hold for a menu. */
    private KeyArc.Key appKey() {
        KeyArc.Key k = new KeyArc.Key(yours("label"), 1.05f, -5).style(3);
        k.press = new KeyArc.Press() {
            private static final int STEP = 22;
            private float x0, y0, y;
            private boolean sliding, off, menu; // off: it slid, so it isn't a tap
            private final Runnable held = () -> { off = true; menu = appPie(x0, y0); };
            @Override public void down(float px, float py) { x0 = px; y0 = py; y = 0; sliding = off = menu = false; handler.postDelayed(held, 420); }
            @Override public void move(float dx, float dy) {
                if (menu) { pieMove(x0 + look.dp(dx), y0 + look.dp(dy)); return; }
                if (!sliding) {
                    if (off || Math.hypot(dx, dy) < 10) return;
                    sliding = off = true;
                    handler.removeCallbacks(held);
                }
                for (; Math.abs(dy - y) >= STEP; y += STEP * Math.signum(dy - y)) {
                    command(dy > y ? "@next" : "@previous");
                    w.feel(WindowBar.TICK);
                }
            }
            @Override public void up(boolean cancelled) {
                handler.removeCallbacks(held);
                if (menu) pieEnd(!cancelled);
                else if (!off && !cancelled) command("@app");
            }
        };
        return k;
    }
    /** Ready messages for that app, sent at once: tap for the first, slide for the others. The PC knows the words. */
    private KeyArc.Key goKey() {
        KeyArc.Key k = new KeyArc.Key(yours("go"), 0.95f, -6).style(3);
        k.press = new KeyArc.Press() {
            private float x0, y0;
            @Override public void down(float x, float y) {
                x0 = x;
                y0 = y;
                if (problem != null) return;
                pieWindow = null;
                JSONArray r = yours == null ? null : yours.optJSONArray("replies");
                if (r == null) { w.tell("The PC can't tell what this key sends. See More > Your keys"); return; }
                Pie.Slice[] slices = new Pie.Slice[8];
                for (int i = 0; i < 8; i++) slices[i] = reply(r, i + 1);
                pie.open("Send", reply(r, 0), slices, x, y);
            }
            @Override public void move(float dx, float dy) { pieMove(x0 + look.dp(dx), y0 + look.dp(dy)); }
            @Override public void up(boolean cancelled) {
                if (pie.isOpen()) pieEnd(!cancelled);
                else if (!cancelled && problem != null) w.tell("The PC isn't connected. Nothing was sent");
            }
        };
        return k;
    }
    private static Pie.Slice reply(JSONArray r, int i) { return r.isNull(i) ? null : slice(r.optString(i), "@reply " + r.optString(i)); }

    private boolean appPie(float x, float y) {
        if (problem != null) return false;
        pieWindow = null;
        Pie.Slice[] s = new Pie.Slice[8];
        if (can("new")) s[6] = slice("New " + yours("noun"), "@new");
        if (can("search")) s[fit.right ? 4 : 0] = slice("Search", "@search");
        if (s[6] == null && s[fit.right ? 4 : 0] == null) return false;
        pie.open(yours("label"), null, s, x, y);
        w.feel(WindowBar.HOLD);
        return true;
    }

    /** Tap to go to the chat box, slide up or down through the chats, threads or tabs, sideways through the windows, hold for a menu. */
    private KeyArc.Key chatKey() {
        KeyArc.Key k = new KeyArc.Key("Chat", 1.05f, -2);
        k.press = new KeyArc.Press() {
            private static final int STEP = 22, WIDE = 34;
            private float x0, y0, x, y;
            private boolean sliding, sideways, menu;
            private int at; // the window gone to
            private final Runnable held = () -> menu = pieOpen(null, x0, y0);
            @Override public void down(float px, float py) { x0 = px; y0 = py; x = y = 0; sliding = menu = false; handler.postDelayed(held, 420); }
            @Override public void move(float dx, float dy) {
                if (menu) { pieMove(x0 + look.dp(dx), y0 + look.dp(dy)); return; }
                if (!sliding) {
                    if (Math.hypot(dx, dy) < 10) return;
                    sliding = true;
                    sideways = Math.abs(dx) > Math.abs(dy); // one or the other until the thumb lifts
                    handler.removeCallbacks(held);
                    for (at = windows.length() - 1; at > 0 && !windows.optJSONObject(at).optBoolean("focused"); ) at--;
                }
                if (sideways) {
                    for (; Math.abs(dx - x) >= WIDE; x += WIDE * Math.signum(dx - x)) {
                        int to = at + (dx > x ? 1 : -1);
                        if (to < 0 || to >= windows.length()) { w.feel(WindowBar.END); continue; }
                        at = to;
                        focus(windows.optJSONObject(at).optString("id"));
                        w.feel(WindowBar.TICK);
                    }
                    return;
                }
                for (; Math.abs(dy - y) >= STEP; y += STEP * Math.signum(dy - y)) {
                    command(dy > y ? "next chat" : "previous chat");
                    w.feel(WindowBar.TICK);
                }
            }
            @Override public void up(boolean cancelled) {
                handler.removeCallbacks(held);
                if (menu) pieEnd(!cancelled);
                else if (!sliding && !cancelled) command("chat box");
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
        KeyArc.Key k = new KeyArc.Key("Enter", 1.25f, ENTER).style(1);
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
        KeyArc.Key k = new KeyArc.Key("⌫", 0.95f, BACK);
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
        pad.motion.scale = Motion.scale(Dial.scale(w.pointerSpeed()));
        rail.scale = Dial.scale(w.prefs.getInt("scroll", 0));
        live = new Live(w, this);
        stayOn();
        render();
    }

    @Override protected void onStop() {
        super.onStop();
        if (front == this) front = null;
        if (w.listener == onChange) w.listener = null;
        wifi.release();
        endTalk();
        live.close(); // the PC lets go of anything still pressed
        live = null;
        pad.forget();
        handler.removeCallbacks(idle);
        Arrays.fill(latched, false);
        chord = false;
        pie.close();
        grid.close();
        if (blind) blind(false);
        onStrip(null);
    }

    @Override public void onConnection(boolean connected, String why) {
        problem = connected ? null : why == null ? "PC not reachable. Trying again…" : why;
        Arrays.fill(latched, false); // the PC released them
        pad.forget();
        if (connected) {
            w.refresh();
        }
        render();
    }
    @Override public void onStrip(JSONObject s) {
        kind = s == null || s.isNull("kind") ? null : s.optString("kind");
        bar.show(s);
        JSONArray now = s == null ? null : s.optJSONArray("windows");
        windows = now == null ? new JSONArray() : now;
        JSONArray all = s == null ? null : s.optJSONArray("open");
        everywhere = all == null ? windows : all; // an older PC side only tells about this workspace
        for (int i = 0; i < everywhere.length(); i++) {
            JSONObject o = everywhere.optJSONObject(i);
            if (!o.optBoolean("focused")) continue;
            recent.remove(o.optString("id"));
            recent.add(0, o.optString("id"));
            if (recent.size() > 50) recent.remove(50);
        }
        render();
    }
    @Override public void onReply(JSONObject r) { w.commandReply(r); }
    @Override public void onError(String message) { w.tell(message); }

    private void render() {
        boolean on = problem == null;
        if (w.recording()) oldStatus = null;
        boolean news = !w.status.equals(oldStatus);
        int[] ink = w.recordingCommand() ? new int[] {look.tertiary, look.onTertiary} : new int[] {look.primary, look.onPrimary};
        String under = on ? "" : problem; // the connection matters more than how the last one went
        int underInk = on ? look.dim : look.onErrorBox;
        if (w.recording()) words.show(w.status, ink[0], 34, under, underInk, true, true);
        else if (w.sending > 0) words.show(w.status, look.dim, 26, under, underInk, true, false);
        else if (news && w.text != null) words.show(w.text, look.onSurface, 34, on ? w.status : under, on && !w.failed ? look.dim : look.onErrorBox, false, false);
        else if (news) words.show(w.status, w.failed ? look.onErrorBox : look.onSurface, 26, under, underInk, false, false);
        else if (!on) words.show(problem, look.onErrorBox, 26, "", 0, false, false);
        else if (touches < 40) words.show(HINT, look.dim, 17, "", 0, false, false);
        else words.show("Hold Talk and speak", look.dim, 26, "", 0, false, false);
        if (w.recording()) talk.show(TalkPad.LISTENING, "Listening", ink[0], ink[1]);
        else if (w.sending > 0) talk.show(TalkPad.SENDING, "Sending", look.secondaryBox, look.onSecondaryBox);
        else talk.show(TalkPad.IDLE, "Talk", look.primaryBox, look.onPrimaryBox);
        builtRing = build(ring, ringKeys(), builtRing);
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
