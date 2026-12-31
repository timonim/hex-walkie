package local.hexwalkie;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Settings and the less used controls, and talking without the side buttons. */
public class MainActivity extends Activity {
    private static final String[] MODES = {"auto", "en", "he"}, MODE_NAMES = {"Auto", "English", "עברית"};

    private Walkie w;
    private Look look;
    private TextView pc, status, heard, hint;
    private final Look.Button[] modes = new Look.Button[3];
    private Look.Button enable, retry, command, auto, confirm;
    private LinearLayout ask, act;
    private TalkPad pad;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable onChange = this::render;
    private final Runnable poll = new Runnable() {
        @Override public void run() { w.refresh(); handler.postDelayed(this, 10_000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        w = Walkie.get(this);
        look = new Look(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(look.surface);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(i.left + dp(16), i.top + dp(8), i.right + dp(16), i.bottom + dp(12));
            return WindowInsets.CONSUMED;
        });

        LinearLayout top = row();
        top.addView(look.label(24, 700, look.onSurface));
        ((TextView) top.getChildAt(0)).setText("More");
        pc = look.label(14, 600, look.dim);
        pc.setGravity(Gravity.END);
        top.addView(pc, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(top, new LinearLayout.LayoutParams(-1, dp(44)));

        LinearLayout group = row();
        for (int i = 0; i < 3; i++) {
            String mode = MODES[i];
            modes[i] = look.new Button(MODE_NAMES[i], 15).tap(() -> w.setLanguage(mode));
            join(group, modes[i], i, 3);
        }
        root.addView(group, below(6, 48));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(16), dp(20), dp(16));
        GradientDrawable box = new GradientDrawable();
        box.setColor(look.container);
        box.setCornerRadius(dp(28));
        card.setBackground(box);
        card.setMinimumHeight(dp(104));
        status = look.label(15, 600, look.dim);
        card.addView(status);
        heard = look.label(20, 500, look.onSurface);
        heard.setMaxLines(4);
        heard.setEllipsize(TextUtils.TruncateAt.END);
        heard.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        card.addView(heard, below(4, -2));
        root.addView(card, below(10, -2));

        enable = look.new Button("Buttons are off. Tap to enable them", 15).colors(look.errorBox, look.onErrorBox)
                .tap(() -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(enable, below(10, 52));
        retry = look.new Button("", 15).colors(look.secondaryBox, look.onSecondaryBox).tap(() -> w.retryUnsent());
        retry.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this).setMessage("Delete the kept recordings?")
                    .setPositiveButton("Delete", (d, x) -> w.discardUnsent()).setNegativeButton("Keep", null).show();
            return true;
        });
        root.addView(retry, below(10, 52));

        pad = new TalkPad(this, look, w);
        Look.hold(pad, new Look.Hold() {
            boolean mine;
            @Override public void down() { mine = w.start(false); }
            @Override public void up() { if (mine) w.stop(); }
        });
        LinearLayout.LayoutParams fill = below(4, 0);
        fill.weight = 1;
        root.addView(pad, fill);

        hint = look.label(13, 500, look.dim);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint, below(2, -2));

        ask = row();
        confirm = look.new Button("", 17).corners(36, 8).colors(look.errorBox, look.onErrorBox).tap(() -> w.confirm());
        confirm.setEllipsize(TextUtils.TruncateAt.END);
        ask.addView(confirm, new LinearLayout.LayoutParams(0, -1, 2));
        LinearLayout.LayoutParams no = new LinearLayout.LayoutParams(0, -1, 1);
        no.leftMargin = dp(4);
        ask.addView(look.new Button("Cancel", 15).corners(8, 36).colors(look.high, look.onSurface).tap(() -> w.cancelAsk()), no);
        root.addView(ask, below(10, 60));

        command = look.new Button("Hold for command", 16).corners(36, 8);
        Look.hold(command, new Look.Hold() {
            boolean mine;
            @Override public void down() { mine = w.start(true); }
            @Override public void up() { if (mine) w.stop(); }
        });
        act = row();
        act.addView(command, new LinearLayout.LayoutParams(0, -1, 5));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -1, 3);
        right.leftMargin = dp(4);
        act.addView(look.new Button("‹ Touchpad", 16).corners(8, 36).colors(look.secondaryBox, look.onSecondaryBox)
                .tap(this::finish), right);
        root.addView(act, below(10, 60));

        LinearLayout setup = row();
        join(setup, plain("Fit to thumb").tap(() -> { startActivity(new Intent(this, TouchActivity.class).putExtra(TouchActivity.FIT, true)); finish(); }), 0, 3);
        join(setup, plain("Your keys").tap(() -> startActivity(new Intent(this, KeysActivity.class))), 1, 3);
        join(setup, plain("Gestures").tap(this::gestures), 2, 3);
        root.addView(setup, below(10, 48));
        root.addView(new Dial(this, look, "Pointer speed", w.pointerSpeed(), v -> w.prefs.edit().putInt("pointer", v).apply()), below(10, 48));
        root.addView(new Dial(this, look, "Scroll speed", w.prefs.getInt("scroll", 0), v -> w.prefs.edit().putInt("scroll", v).apply()), below(4, 48));

        LinearLayout keys = row();
        Look.Button enter = look.new Button("Enter", 15).colors(look.primary, look.onPrimary).tap(() -> w.enter());
        auto = look.new Button("", 14).tap(() -> {
            w.prefs.edit().putBoolean("autoSend", !w.prefs.getBoolean("autoSend", false)).apply();
            render();
        });
        join(keys, enter, 0, 2);
        join(keys, auto, 1, 2);
        root.addView(keys, below(10, 52));

        LinearLayout more = row();
        join(more, plain("Undo").tap(() -> w.key("undo", "Sent Ctrl+Z")), 0, 3);
        join(more, plain("Clear").tap(() -> w.key("clear", "Sent Clear")), 1, 3);
        join(more, plain("Paste last").tap(() -> w.key("paste-last", "Pasted last dictation")), 2, 3);
        root.addView(more, below(4, 48));
        setContentView(root);

        int light = look.night() ? 0 : WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(light,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != 0)
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
    }

    @Override protected void onStart() {
        super.onStart();
        w.listener = onChange;
        w.forgetOldStatus();
        render();
        handler.post(poll);
    }

    @Override protected void onStop() {
        super.onStop();
        if (w.listener == onChange) w.listener = null; // the touchpad screen may have taken over
        handler.removeCallbacks(poll);
    }

    private void render() {
        pc.setText(w.online == null ? "PC –" : w.online ? "●  PC connected" : "○  PC not reachable");
        pc.setTextColor(w.online == null || w.online ? look.dim : look.onErrorBox);
        for (int i = 0; i < 3; i++) {
            boolean on = MODES[i].equals(w.language); // none is selected while it is unknown
            modes[i].colors(on ? look.primary : look.high, on ? look.onPrimary : look.onSurface).selected(on);
        }
        status.setText(w.status);
        heard.setText(w.text == null ? "" : w.text);
        heard.setVisibility(TextUtils.isEmpty(w.text) ? View.GONE : View.VISIBLE);

        enable.setVisibility(ButtonService.running ? View.GONE : View.VISIBLE);
        hint.setText(!ButtonService.running ? "Buttons: –" : ButtonService.rootActive
                ? "Hold Bixby to dictate · Volume Down for commands" : "No root: the buttons need the screen on");
        if (ButtonService.rootActive) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int n = w.unsent().length;
        retry.setVisibility(n > 0 && w.sending == 0 ? View.VISIBLE : View.GONE);
        retry.setText("Paste " + n + " unsent now · hold to delete");

        boolean commanding = w.recordingCommand();
        if (w.recording())
            pad.show(TalkPad.LISTENING, "Listening", commanding ? look.tertiary : look.primary, commanding ? look.onTertiary : look.onPrimary);
        else if (w.sending > 0) pad.show(TalkPad.SENDING, "Sending", look.secondaryBox, look.onSecondaryBox);
        else pad.show(TalkPad.IDLE, "Hold to talk", look.primaryBox, look.onPrimaryBox);
        command.colors(commanding ? look.tertiary : look.tertiaryBox, commanding ? look.onTertiary : look.onTertiaryBox);
        ask.setVisibility(w.asking() ? View.VISIBLE : View.GONE);
        act.setVisibility(w.asking() ? View.GONE : View.VISIBLE);
        if (w.asking()) confirm.setText(w.askLabel);

        boolean on = w.prefs.getBoolean("autoSend", false);
        auto.setText(on ? "Auto-Enter on" : "Auto-Enter off");
        auto.colors(on ? look.secondaryBox : look.high, on ? look.onSecondaryBox : look.onSurface).selected(on);
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { return "–"; }
    }
    private void gestures() {
        new AlertDialog.Builder(this).setTitle("All gestures  ·  " + version()).setPositiveButton("Close", null).setMessage(
                "PAD\nMove slowly for small buttons, quickly to cross the screen\nFlick: the pointer flies on. Touch to stop it\nTo go further, lift your thumb and start again\nTap: click\nHold still: right click\nHold still, then slide: copy, paste, tabs, undo and more. Slide back to cancel\nTap, then hold and move: drag. You can lift your thumb briefly to move it back.\n"
                + "Hold Volume Up and slide: move the windows, or up and down for workspaces\nTwo to four fingers: as on a laptop\n\n"
                + "SIDE STRIP\nSlide to scroll, flick to keep going\nKeep circling with the thumb: scroll without end\nHold, then slide up or down: jump to the top or bottom, or the dark screen\n\n"
                + "APPS\nHold: every open app appears, the last used nearest the thumb. Slide to one and let go\nSlide back, or let go without sliding: nothing happens\nTap: back to the previous app\n\nAROUND THE PAD\nThe app in front, where a dictation goes: tap for all windows, slide to move, resize or close it\nThe language: tap to change it\nIn the dark screen, a ring of windows outside the pad: sweep, then tap to go there\n\n"
                + "TALK\nHold it while you speak\n\n"
                + "KEYS\nApp key (the first green one): tap to go to its app, slide up or down through its chats or tabs, hold for a new one or search\nMessage key (the second green one): tap to send its first message to that app, slide for the others. From another app it only goes there\nMore > Your keys changes the app and the messages\nChat (after • • •): tap to go to the chat box, slide up or down for the previous or next thread, chat or tab, sideways for the windows, hold for a new one\nClick a chat box once and dictate, and Chat finds it from then on\nEnter: slide up for a new line\n⌫: slide left to delete words\n• • •: tap for Esc, Tab, arrows, Ctrl and Window (move, resize, close), slide to move the text cursor, hold for Dark, Language and more\n\n"
                + "SIDE BUTTONS\nBixby: hold to dictate, tap for Enter, twice for language, three times to open the touchpad\n"
                + "Volume Down: hold for a command, tap to confirm one\n\n"
                + "SAY\n“Scratch that”, “other language”, “click”, “next thread”, “chat box”, “copy this line”, “remember this as work mode”, “what can I say”").show();
    }

    // ---- layout helpers ----

    private int dp(float v) { return Math.round(look.dp(v)); }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private Look.Button plain(String s) { return look.new Button(s, 15).colors(look.high, look.onSurface); }
    private LinearLayout.LayoutParams below(int gap, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, height > 0 ? dp(height) : height);
        p.topMargin = dp(gap);
        return p;
    }
    /** Adds a button to a connected group: outer corners round, inner ones nearly square. */
    private void join(LinearLayout row, Look.Button b, int i, int count) {
        b.corners(i == 0 ? 26 : 8, i == count - 1 ? 26 : 8);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
        if (i > 0) p.leftMargin = dp(3);
        row.addView(b, p);
    }
}
