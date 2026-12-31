package local.hexwalkie;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Changes the app key and the message key. The PC keeps them (keys.py) and has the last word on what is valid. */
public class KeysActivity extends Activity {
    private static final String[] SHORTCUTS = {"next", "previous", "new", "search"},
            SHORTCUT_NAMES = {"Slide down: next", "Slide up: previous", "Hold: new", "Hold: search"};
    /** Places in the list, in the order shown: the tap, then clockwise from the top. */
    private static final int[] ORDER = {0, 7, 8, 1, 2, 3, 4, 5, 6};
    private static final String[] WAYS = {"Tap", "Right", "Down right", "Down", "Down left", "Left", "Up left", "Up", "Up right"};

    private Walkie w;
    private Look look;
    private LinearLayout form;
    private TextView note;
    private Look.Button save, app;
    private JSONArray apps; // null until the PC has answered
    private JSONObject none;
    private String chosen, before; // the app's id or null; what was loaded
    private EditText label, go;
    private final EditText[] shortcuts = new EditText[4], names = new EditText[9], texts = new EditText[9];
    private boolean busy;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        w = Walkie.get(this);
        look = new Look(this);
        LinearLayout root = column();
        root.setBackgroundColor(look.surface);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(i.left + dp(16), i.top + dp(8), i.right + dp(16), i.bottom + dp(12));
            return WindowInsets.CONSUMED;
        });
        TextView title = look.label(24, 700, look.onSurface);
        title.setText("Your keys");
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title, new LinearLayout.LayoutParams(-1, dp(44)));
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        form = column();
        scroll.addView(form);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        note = look.label(14, 600, look.onErrorBox);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(note, below(8, -2));
        LinearLayout bar = new LinearLayout(this);
        bar.addView(look.new Button("Defaults", 15).corners(28, 8).colors(look.high, look.onSurface).tap(this::defaults), new LinearLayout.LayoutParams(0, -1, 1));
        save = look.new Button("Save", 16).corners(8, 28).colors(look.primary, look.onPrimary).tap(this::save);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 2);
        p.leftMargin = dp(4);
        bar.addView(save, p);
        root.addView(bar, below(8, 56));
        setContentView(root);
        int light = look.night() ? 0 : WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(light,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::leave);
        ask(null, false);
    }

    // ---- to and from the PC ----

    /** body null: only fetch. */
    private void ask(JSONObject body, boolean leaveAfter) {
        busy = true;
        say(body == null ? "Asking the PC…" : "Saving…", false);
        w.keys(body, (r, problem) -> {
            if (isDestroyed()) return;
            busy = false;
            if (r == null) {
                say(problem, true);
                if (apps == null) offerRetry();
                return;
            }
            if (leaveAfter) { finish(); return; }
            say("", false);
            apps = r.optJSONArray("apps");
            none = r.optJSONObject("none");
            fill(r.optJSONObject("keys"));
        });
    }
    private void say(String s, boolean bad) {
        note.setText(s);
        note.setTextColor(bad ? look.onErrorBox : look.dim);
        note.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
        save.setAlpha(apps == null || busy ? 0.4f : 1);
        save.setEnabled(apps != null && !busy);
    }
    private void offerRetry() {
        form.removeAllViews();
        form.addView(look.new Button("Try again", 16).colors(look.high, look.onSurface).tap(() -> { if (!busy) ask(null, false); }), below(12, 52));
    }
    private void save() {
        if (apps == null || busy) return;
        try { ask(new JSONObject().put("keys", collect()), true); } catch (JSONException e) { say(e.getMessage(), true); }
    }
    private void defaults() {
        if (busy) return;
        new AlertDialog.Builder(this).setMessage("Go back to the default app and messages? Yours will be deleted.")
                .setPositiveButton("Use defaults", (d, x) -> {
                    try { ask(new JSONObject().put("keys", JSONObject.NULL), false); } catch (JSONException e) { say(e.getMessage(), true); }
                }).setNegativeButton("Keep mine", null).show();
    }
    private void leave() {
        boolean changed = false;
        try { changed = apps != null && !collect().toString().equals(before); } catch (JSONException e) { /* then there is nothing to lose */ }
        if (!changed) { finish(); return; }
        new AlertDialog.Builder(this).setMessage("Leave without saving?")
                .setPositiveButton("Leave", (d, x) -> finish()).setNegativeButton("Stay", null).show();
    }

    // ---- the form ----

    private void fill(JSONObject k) {
        form.removeAllViews();
        chosen = k.isNull("app") ? null : k.optString("app");
        heading("The app key", "Goes to one app from anywhere, then through its chats or tabs.");
        app = look.new Button("", 16).colors(look.tertiaryBox, look.onTertiaryBox).tap(this::choose);
        form.addView(app, below(10, 52));
        label = row("Name on the key", k.optString("label"), "", 8);
        JSONObject own = k.optJSONObject("shortcuts");
        for (int i = 0; i < 4; i++) shortcuts[i] = row(SHORTCUT_NAMES[i], own == null ? "" : own.optString(SHORTCUTS[i]), "", 40);
        for (EditText s : shortcuts) s.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        showApp();

        heading("The message key", "Sends a ready message to that app. Tap for the first, slide for the others. Leave one empty to drop it.");
        go = row("Name on the key", k.optString("go"), "", 8);
        JSONArray replies = k.optJSONArray("replies");
        for (int at : ORDER) {
            JSONArray r = replies == null ? null : replies.optJSONArray(at);
            names[at] = row(at == 0 ? "Tap" : "Slide " + WAYS[at].toLowerCase(java.util.Locale.ROOT), r == null ? "" : r.optString(0), "Name", 14);
            texts[at] = field(r == null ? "" : r.optString(1), "What is sent", 500);
            texts[at].setContentDescription(WAYS[at] + ": what is sent");
            texts[at].setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
            form.addView(texts[at], below(4, 48));
        }
        try { before = collect().toString(); } catch (JSONException e) { before = null; }
        say("", false);
    }

    private JSONObject collect() throws JSONException {
        JSONObject s = new JSONObject();
        for (int i = 0; i < 4; i++) if (!text(shortcuts[i]).isEmpty()) s.put(SHORTCUTS[i], text(shortcuts[i]));
        JSONArray replies = new JSONArray();
        for (int i = 0; i < 9; i++)
            replies.put(text(names[i]).isEmpty() && text(texts[i]).isEmpty() ? JSONObject.NULL : new JSONArray().put(text(names[i])).put(text(texts[i])));
        return new JSONObject().put("app", chosen == null ? JSONObject.NULL : chosen).put("label", text(label)).put("shortcuts", s)
                .put("go", text(go)).put("replies", replies);
    }
    private static String text(EditText e) { return e.getText().toString().trim(); }

    private JSONObject chosenApp() {
        for (int i = 0; chosen != null && i < apps.length(); i++) if (chosen.equals(apps.optJSONObject(i).optString("id"))) return apps.optJSONObject(i);
        return null;
    }
    /** The app's name, and what its shortcuts are if none are typed. */
    private void showApp() {
        JSONObject a = chosenApp(), known = a == null ? none : a.optJSONObject("known");
        app.setText(chosen == null ? "Choose an app" : a == null ? chosen + " (not installed)" : a.optString("name"));
        for (int i = 0; i < 4; i++) {
            String s = known == null ? "" : known.optString(SHORTCUTS[i]);
            shortcuts[i].setHint(s.isEmpty() ? "None" : s);
        }
    }
    private void choose() {
        String[] list = new String[apps.length()];
        int now = -1;
        for (int i = 0; i < list.length; i++) {
            JSONObject a = apps.optJSONObject(i);
            list[i] = a.optString("name") + (a.optBoolean("open") ? "  ·  open" : "");
            if (a.optString("id").equals(chosen)) now = i;
        }
        new AlertDialog.Builder(this).setTitle("Which app?").setSingleChoiceItems(list, now, (d, i) -> {
            JSONObject a = apps.optJSONObject(i);
            if (!a.optString("id").equals(chosen)) {
                chosen = a.optString("id");
                String name = a.optString("name"), first = name.split(" ")[0];
                label.setText(name.length() <= 8 ? name : first.length() <= 8 ? first : first.substring(0, 8));
                for (EditText s : shortcuts) s.setText(""); // they were the other app's
                showApp();
            }
            d.dismiss();
        }).setNegativeButton("Cancel", null).show();
    }

    // ---- layout helpers ----

    private int dp(float v) { return Math.round(look.dp(v)); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout.LayoutParams below(int gap, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, height > 0 ? dp(height) : height);
        p.topMargin = dp(gap);
        return p;
    }
    private void heading(String title, String about) {
        TextView t = look.label(18, 700, look.onSurface), a = look.label(14, 500, look.dim);
        t.setText(title);
        a.setText(about);
        form.addView(t, below(form.getChildCount() == 0 ? 8 : 32, -2));
        form.addView(a, below(4, -2));
    }
    private EditText field(String value, String hint, int most) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextSize(16);
        e.setTypeface(Look.weight(500));
        e.setTextColor(look.onSurface);
        e.setHintTextColor(look.dim);
        e.setHint(hint);
        e.setFilters(new InputFilter[] {new InputFilter.LengthFilter(most)});
        e.setText(value);
        e.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        e.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable box = new GradientDrawable();
        box.setColor(look.high);
        box.setCornerRadius(dp(16));
        e.setBackground(box);
        e.setOnFocusChangeListener((v, on) -> box.setStroke(on ? dp(2) : 0, look.primary));
        return e;
    }
    /** What it is, and a short field for it. */
    private EditText row(String what, String value, String hint, int most) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = look.label(15, 600, look.onSurface);
        t.setText(what);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        EditText e = field(value, hint, most);
        e.setContentDescription(what);
        l.addView(e, new LinearLayout.LayoutParams(dp(176), -1));
        form.addView(l, below(12, 48));
        return e;
    }
}
