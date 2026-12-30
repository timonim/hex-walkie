package local.hexwalkie;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Status and controls. Without root it keeps the screen on, which the Bixby button then needs. */
public class MainActivity extends Activity {
    private static final int CARD = 0xFF10131A, LINE = 0xFF262E40, FG = 0xFFF3F5F8, DIM = 0xFF8B95A7;
    private static final int RED = 0xFFEF4444, AMBER = 0xFFF59E0B, GREEN = 0xFF22C55E, BLUE = 0xFF3B82F6, PURPLE = 0xFFA855F7;

    private Walkie w;
    private TextView pc, lang, status, heard, pad, auto, enableButton, retry, screen;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override public void run() { w.refresh(); handler.postDelayed(this, 10_000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        w = Walkie.get(this);

        LinearLayout root = column();
        root.setBackgroundColor(Color.BLACK);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(i.left + dp(14), i.top + dp(10), i.right + dp(14), i.bottom + dp(14));
            return WindowInsets.CONSUMED;
        });

        LinearLayout top = row();
        pc = label(15, FG);
        top.addView(pc, new LinearLayout.LayoutParams(0, -2, 1));
        lang = button("–", v -> w.toggleLanguage());
        top.addView(lang, new LinearLayout.LayoutParams(-2, dp(48)));
        root.addView(top);

        enableButton = button("Bixby button is off. Tap to enable it", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(enableButton, gap(-1, dp(52)));

        screen = label(13, DIM);
        root.addView(screen, gap(-1, -2));
        status = label(15, FG);
        root.addView(status, gap(-1, -2));
        heard = label(18, FG);
        heard.setMaxLines(6);
        root.addView(heard, gap(-1, -2));

        retry = button("", v -> w.retryUnsent());
        retry.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this).setMessage("Delete the kept recordings?")
                    .setPositiveButton("Delete", (d, x) -> w.discardUnsent()).setNegativeButton("Keep", null).show();
            return true;
        });
        root.addView(retry, gap(-1, dp(52)));

        pad = label(22, FG);
        pad.setTypeface(Typeface.DEFAULT_BOLD);
        pad.setGravity(Gravity.CENTER);
        pad.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) w.start();
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) w.stop();
            return true;
        });
        LinearLayout.LayoutParams fill = gap(-1, 0);
        fill.weight = 1;
        root.addView(pad, fill);

        LinearLayout r1 = row();
        cell(r1, button("↵ Enter", v -> w.enter()));
        auto = button("", v -> {
            w.prefs.edit().putBoolean("autoSend", !w.prefs.getBoolean("autoSend", false)).apply();
            render();
        });
        cell(r1, auto);
        root.addView(r1, gap(-1, dp(56)));
        LinearLayout r2 = row();
        cell(r2, button("Undo", v -> w.key("undo", "Sent Ctrl+Z")));
        cell(r2, button("Clear", v -> w.key("clear", "Sent Clear")));
        cell(r2, button("Paste last", v -> w.key("paste-last", "Pasted last dictation")));
        root.addView(r2, gap(-1, dp(52)));
        setContentView(root);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != 0)
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
    }

    @Override protected void onStart() {
        super.onStart();
        w.listener = this::render;
        render();
        handler.post(poll);
    }

    @Override protected void onStop() {
        super.onStop();
        w.listener = null;
        handler.removeCallbacks(poll);
    }

    private void render() {
        pc.setText(w.online == null ? "● PC –" : w.online ? "● PC connected" : "● PC not reachable");
        pc.setTextColor(w.online == null ? DIM : w.online ? GREEN : RED);
        boolean he = Walkie.isHebrew(w.language);
        lang.setText(w.language == null ? "–" : Walkie.AUTO.equals(w.language) ? "Auto ⇄" : he ? "עברית ⇄" : w.language.toUpperCase() + " ⇄");
        paint(lang, w.language == null ? LINE : Walkie.AUTO.equals(w.language) ? GREEN : he ? PURPLE : BLUE, 24);
        enableButton.setVisibility(ButtonService.running ? View.GONE : View.VISIBLE);
        paint(enableButton, AMBER, 16);
        screen.setText(!ButtonService.running ? "Bixby button: –" : ButtonService.rootActive
                ? "Bixby button: hold to talk, tap for Enter, double tap for language" : "No root: Bixby button needs the screen on");
        if (ButtonService.rootActive) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status.setText(w.status);
        heard.setText(w.text == null ? "" : w.text);
        int n = w.unsent().length;
        retry.setVisibility(n > 0 && w.sending == 0 ? View.VISIBLE : View.GONE);
        retry.setText("Paste " + n + " unsent now · hold to delete");
        pad.setText(w.recording() ? "LISTENING…" : w.sending > 0 ? "SENDING…" : "HOLD TO TALK");
        paint(pad, w.recording() ? RED : w.sending > 0 ? AMBER : LINE, 28);
        boolean on = w.prefs.getBoolean("autoSend", false);
        auto.setText(on ? "Auto-Enter: ON" : "Auto-Enter: OFF");
        paint(auto, on ? BLUE : LINE, 16);
    }

    // ---- tiny view helpers ----

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private LinearLayout.LayoutParams gap(int width, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        p.topMargin = dp(10);
        return p;
    }
    private void cell(LinearLayout row, View v) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
        if (row.getChildCount() > 0) p.leftMargin = dp(10);
        row.addView(v, p);
    }
    private TextView label(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }
    private TextView button(String s, View.OnClickListener l) {
        TextView t = label(15, FG);
        t.setText(s);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), 0, dp(14), 0);
        paint(t, LINE, 16);
        t.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); l.onClick(v); });
        return t;
    }
    private void paint(View v, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(CARD);
        d.setCornerRadius(dp(radius));
        d.setStroke(dp(stroke == LINE ? 1 : 2), stroke);
        v.setBackground(d);
    }
}
