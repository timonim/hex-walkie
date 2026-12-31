package local.hexwalkie;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONObject;

/** Records, sends and keeps state. Shared by the button service and the screen. Public methods: main thread. */
final class Walkie {
    private static final String TAG = "HexWalkie";
    private static final int RATE = 16000;
    private static final int MAX_BYTES = RATE * 2 * 180; // 3 minutes
    private static final int MIN_BYTES = RATE * 2 * 3 / 10; // 0.3 s
    private static final int TAIL_MS = 150; // people release on the last syllable
    private static final int LANGUAGE_WAIT_MS = 600; // then go by the language last seen
    static final int HOLD_MS = 300; // shorter presses of the button are taps

    private static Walkie instance;
    static synchronized Walkie get(Context c) {
        if (instance == null) instance = new Walkie(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final PowerManager.WakeLock wake;
    private final File unsentDir;
    final SharedPreferences prefs;

    // UI state, main thread only. null means unknown and is shown as a dash.
    private Take current; // the recording in progress, if any
    int sending;
    private int jobs; // everything queued for the PC, recordings included
    String status = "Ready";
    String text;
    Boolean online;
    volatile String language;
    private volatile boolean languageChecked; // since the current press
    private volatile int toggles; // language switches not finished yet; written on the main thread
    Runnable listener;

    private boolean lastClipFailed; // sender thread only
    private SSLContext tls;
    private String base, token;

    private Walkie(Context c) {
        app = c;
        prefs = c.getSharedPreferences("walkie", Context.MODE_PRIVATE);
        unsentDir = new File(c.getFilesDir(), "unsent");
        unsentDir.mkdirs();
        wake = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hexwalkie:send");
        wake.setReferenceCounted(false);
    }

    static final int OLD_DEFAULT = 87; // where the middle of the pointer slider is on the scale it had before 5.5
    int pointerSpeed() {
        int old = prefs.getInt("speed", OLD_DEFAULT) - OLD_DEFAULT;
        return prefs.getInt("pointer", Math.max(-100, Math.min(100, old)));
    }

    void changed() { main.post(() -> { if (listener != null) listener.run(); }); }

    /** Whether the status tells of a failure. */
    boolean failed;
    private volatile boolean failing; // the buzz comes before the words
    private void say(String s, String t) {
        boolean f = failing;
        failing = false;
        main.post(() -> { status = s; failed = f; if (t != null) text = t; if (listener != null) listener.run(); });
    }

    // ---- recording ----

    private static final class Take {
        final long started = SystemClock.uptimeMillis();
        final boolean command;
        Take(boolean command) { this.command = command; }
        volatile boolean stop, discard;
    }

    boolean recording() { return current != null; }
    boolean recordingCommand() { return current != null && current.command; }
    /** Loudness of the mic right now, 0 to 1. */
    volatile float level;

    /** Returns false if it didn't start, so the release of this button means nothing. */
    boolean start(boolean command) {
        if (current != null && !current.stop) return false;
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            buzzFail();
            say("Mic permission needed: open Hex Walkie", null);
            return false;
        }
        Take t = new Take(command);
        text = null; // what was heard before has nothing to do with this one
        current = t;
        wake.acquire(5 * 60_000);
        say(command ? "Listening for a command…" : "Listening…", null);
        languageChecked = false;
        if (!command) { fixUntil = 0; refresh(); }
        new Thread(() -> record(t), "record").start();
        return true;
    }

    void stop() { if (current != null) current.stop = true; }

    /** It was a tap, not speech. */
    void discard() {
        if (current == null) return;
        current.discard = true;
        current.stop = true;
        current = null;
        changed();
    }

    private void record(Take t) {
        ByteArrayOutputStream pcm = new ByteArrayOutputStream(RATE * 2 * 20);
        String error = null;
        boolean silent = true;
        AudioRecord rec = null;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Mic unavailable");
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Mic is in use");
            byte[] buf = new byte[RATE / 25 * 2]; // 40 ms
            long until = Long.MAX_VALUE;
            boolean first = true;
            while (!t.discard && pcm.size() < MAX_BYTES && System.currentTimeMillis() < until) {
                int n = rec.read(buf, 0, buf.length);
                if (n < 0) throw new IOException("Mic stopped (" + n + ")");
                // Felt only once audio is flowing and the press is long enough not to be a tap.
                long held = SystemClock.uptimeMillis() - t.started;
                if (toggles > 0 && !t.command) first = false; // the switch confirms itself, and names the language
                if (first && held >= HOLD_MS && (t.command || languageChecked || held >= LANGUAGE_WAIT_MS)) {
                    first = false;
                    if (t.command) buzzCommand(); else buzzListening();
                }
                level = loudness(buf, n);
                for (int i = 0; i < n && silent; i++) if (buf[i] != 0) silent = false;
                pcm.write(buf, 0, n);
                if (t.stop && until == Long.MAX_VALUE) until = System.currentTimeMillis() + TAIL_MS;
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "record", e);
            error = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            if (rec != null) rec.release();
            level = 0;
        }
        final String err = error;
        final boolean mute = silent;
        main.post(() -> {
            if (current == t) current = null;
            if (t.discard) { releaseWake(); return; }
            // A recording cut short by an error is still sent if there's enough of it.
            if (pcm.size() < MIN_BYTES) {
                if (err != null) buzzFail();
                say(err != null ? err : "Too short: hold while speaking", null);
                releaseWake();
            } else if (mute) {
                buzzFail();
                say("Android is muting the mic", null);
                releaseWake();
            } else if (t.command) {
                queueCommand(wav(pcm.toByteArray()));
            } else {
                queue(UUID.randomUUID().toString(), wav(pcm.toByteArray()), prefs.getBoolean("autoSend", false), null);
            }
        });
    }

    private static float loudness(byte[] b, int n) {
        double sum = 0;
        for (int i = 0; i + 1 < n; i += 2) { double s = (short) (b[i] & 0xff | b[i + 1] << 8); sum += s * s; }
        double db = 10 * Math.log10(sum / Math.max(1, n / 2) + 1); // 0 to 90
        return (float) Math.max(0, Math.min(1, (db - 30) / 45));
    }

    private void releaseWake() { if (current == null && jobs == 0 && wake.isHeld()) wake.release(); }

    private static byte[] wav(byte[] pcm) {
        ByteBuffer b = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + pcm.length).put("WAVEfmt ".getBytes()).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(pcm.length).put(pcm);
        return b.array();
    }

    // ---- sending ----

    private void queue(String id, byte[] wav, boolean autoSend, File kept) {
        sending++;
        say("Sending to PC…", null);
        job(() -> {
            lastClipFailed = !send(id, wav, autoSend, kept);
            main.post(() -> { sending--; changed(); });
        });
    }

    /** Runs in order after everything already queued, so Enter can't overtake a dictation. */
    private void job(Runnable r) {
        jobs++;
        wake.acquire(5 * 60_000);
        sender.execute(() -> {
            try { r.run(); } finally { main.post(() -> { jobs--; releaseWake(); }); }
        });
    }

    /** Returns true if the text was pasted. */
    private boolean send(String id, byte[] wav, boolean autoSend, File kept) {
        Exception last = null;
        for (int i = 0; i < 3; i++) {
            try {
                if (i > 0) { say("Retrying (" + (i + 1) + "/3)…", null); Thread.sleep(1000L * i); }
                JSONObject r = call("/api/transcribe", wav, "audio/wav", 100_000,
                        "X-Auto-Send", autoSend ? "1" : "0", "X-Clip-Id", id);
                setOnline(true);
                if (kept != null) kept.delete(); // the PC has answered for this recording
                String heard = r.isNull("text") ? null : r.optString("text");
                if (r.optBoolean("ok")) {
                    buzz(20);
                    main.post(() -> fixableNow(r));
                    say((autoSend ? "Pasted + sent" : "Pasted") + languageLabel(r.optString("language")) + String.format(java.util.Locale.ROOT, ", %.1f s", r.optInt("elapsed_ms") / 1000f), heard);
                } else {
                    buzzFail();
                    say(r.optString("error", "The PC reported a failure"), heard);
                }
                return r.optBoolean("ok");
            } catch (Exception e) {
                Log.w(TAG, "send", e);
                last = e;
                if (e instanceof Unpaired) break;
            }
        }
        buzzFail();
        if (!(last instanceof Unpaired)) setOnline(false);
        String why = last instanceof Unpaired ? last.getMessage() : "Can't reach the PC";
        try {
            if (kept == null) {
                Files.write(new File(unsentDir, System.currentTimeMillis() + "_" + id + ".wav").toPath(), wav);
            }
            say(why + ". Recording kept.", null);
        } catch (IOException e) {
            say(why + ". Recording lost: " + e.getMessage(), null);
        }
        return false;
    }

    // ---- commands ----

    private static final int COMMAND_MAX_AGE_MS = 15_000; // later than this it would come as a surprise
    private String askId;
    /** What the PC wants confirmed, e.g. "Close Zen Browser". Main thread only. */
    String askLabel;
    private final Runnable askExpired = () -> { if (askLabel != null) { endAsk(); say("Not confirmed. Nothing was done", null); } };

    boolean asking() { return askLabel != null; }
    private void endAsk() { askId = askLabel = null; main.removeCallbacks(askExpired); changed(); }

    /** Unlike dictations, commands are never kept for later. */
    private void queueCommand(byte[] wav) {
        boolean afterClip = sending > 0;
        long born = SystemClock.elapsedRealtime();
        String id = UUID.randomUUID().toString();
        sending++;
        endAsk(); // the PC drops its question when another command arrives
        say("Sending command…", null);
        job(() -> {
            if (afterClip && lastClipFailed) {
                buzzFail();
                say("Command skipped: what came before it failed", null);
            } else {
                lastClipFailed = !sendCommand(id, wav, born);
            }
            main.post(() -> { sending--; changed(); });
        });
    }

    private boolean sendCommand(String id, byte[] wav, long born) {
        String why = null;
        for (int i = 0; i < 2; i++) {
            if (SystemClock.elapsedRealtime() - born > COMMAND_MAX_AGE_MS) {
                if (why == null) why = "Command dropped: the PC was busy for too long";
                break;
            }
            try {
                JSONObject r = call("/api/command", wav, "audio/wav", 20_000, "X-Clip-Id", id); // the id stops it running twice
                setOnline(true);
                return commandReply(r);
            } catch (Unpaired e) {
                why = e.getMessage();
                break;
            } catch (java.net.ConnectException | java.net.NoRouteToHostException e) {
                setOnline(false);
                why = "Can't reach the PC. The command wasn't kept";
            } catch (Exception e) {
                Log.w(TAG, "command", e);
                setOnline(false);
                why = "No answer from the PC. The command may not have run";
            }
        }
        buzzFail();
        say(why, null);
        return false;
    }

    /** What the PC did with a command. Any thread. */
    boolean commandReply(JSONObject r) {
        String heard = r.isNull("heard") ? null : r.optString("heard"), did = r.optString("did");
        main.post(() -> { fixUntil = 0; if (heard == null) text = null; fixableNow(r); }); // an older dictation says nothing about this
        if (!r.optBoolean("ok")) {
            buzzFail();
            say(r.optString("error", "The PC reported a failure"), heard);
            return false;
        }
        if (r.isNull("confirm")) { buzz(20); say(did, heard); return true; }
        buzzAsk();
        main.post(() -> {
            askId = r.optString("confirm");
            askLabel = did;
            main.removeCallbacks(askExpired);
            main.postDelayed(askExpired, r.optInt("seconds", 10) * 1000L);
        });
        say(did + "?", heard);
        return true;
    }

    // ---- changing the last dictation ----

    private static final int FIX_MS = 20_000; // the PC allows a little longer
    private long fixUntil;
    /** What the last dictation was taken for. Main thread only, like the rest here. */
    String fixLanguage;

    boolean canFix() { return SystemClock.elapsedRealtime() < fixUntil; }
    void cannotFix() { if (fixUntil != 0) { fixUntil = 0; changed(); } }
    private void fixableNow(JSONObject r) {
        if (!r.optBoolean("fixable")) return;
        fixLanguage = r.optString("language");
        fixUntil = SystemClock.elapsedRealtime() + FIX_MS;
        changed();
        main.postDelayed(this::changed, FIX_MS + 50);
    }

    /** "remove", or "other" to redo the same recording in the other language. */
    void fix(String action) {
        fixUntil = 0;
        say("other".equals(action) ? "Trying the other language…" : "Removing…", null);
        job(() -> {
            try {
                JSONObject r = call("/api/fix", new JSONObject().put("action", action).toString()
                        .getBytes(StandardCharsets.UTF_8), "application/json", 60_000);
                boolean ok = r.optBoolean("ok");
                if (ok) buzz(20); else buzzFail();
                main.post(() -> {
                    if (ok) text = r.isNull("text") ? null : r.optString("text"); // removed text is no longer there to show
                    fixableNow(r);
                });
                say(ok ? r.optString("did") : r.optString("error", "The PC reported a failure"), null);
            } catch (Exception e) {
                buzzFail();
                say(e instanceof Unpaired ? e.getMessage() : "No answer from the PC. Check the text there", null);
            }
        });
    }

    /** Without a buzz. */
    void note(String s) { say(s, null); }
    void tell(String s) { buzzFail(); say(s, null); }

    void confirm() { answer(false); }
    void cancelAsk() { answer(true); }

    private void answer(boolean cancel) {
        String id = askId;
        if (id == null) return;
        endAsk();
        say(cancel ? "Cancelling…" : "Confirming…", null);
        job(() -> {
            try {
                JSONObject r = call("/api/confirm", new JSONObject().put("id", id).put("cancel", cancel).toString()
                        .getBytes(StandardCharsets.UTF_8), "application/json", 15_000);
                if (r.optBoolean("ok")) buzz(20); else buzzFail();
                say(r.optBoolean("ok") ? r.optString("did") : r.optString("error", "The PC reported a failure"), null);
            } catch (Exception e) {
                buzzFail();
                say(e instanceof Unpaired ? e.getMessage() : "No answer from the PC. It may not have been done", null);
            }
        });
    }

    File[] unsent() {
        File[] f = unsentDir.listFiles();
        if (f == null) return new File[0];
        Arrays.sort(f);
        return f;
    }

    /** Pastes only: Enter is never pressed for an old recording. */
    void retryUnsent() {
        if (sending > 0) return;
        for (File f : unsent()) {
            try {
                String name = f.getName();
                queue(name.substring(name.indexOf('_') + 1, name.length() - 4), Files.readAllBytes(f.toPath()), false, f);
            } catch (IOException e) {
                say("Couldn't read a kept recording", null);
            }
        }
    }

    void discardUnsent() {
        if (sending > 0) return;
        for (File f : unsent()) f.delete();
        say("Kept recordings deleted", null);
    }

    // ---- PC controls ----

    void refresh() {
        control.execute(() -> {
            try {
                applyStatus(call("/api/status", null, null, 6000));
            } catch (Unpaired e) {
                applyStatus(null);
                say(e.getMessage(), null);
            } catch (Exception e) {
                applyStatus(null);
            }
        });
    }

    private void applyStatus(JSONObject s) {
        boolean ok = s != null && s.optBoolean("ok");
        main.post(() -> {
            online = ok;
            language = ok && !s.isNull("language") ? s.optString("language") : null;
            languageChecked = true;
            statusAt = SystemClock.elapsedRealtime();
            changed();
        });
    }

    private long statusAt = -60_000;
    private void setOnline(boolean v) { main.post(() -> { online = v; if (!v) language = null; changed(); }); }

    /** So the screen opens with a dash instead of what was true a while ago. */
    void forgetOldStatus() {
        if (SystemClock.elapsedRealtime() - statusAt > 15_000) { online = null; language = null; }
    }

    void toggleLanguage() { switchLanguage("/api/toggle-lang", null); }
    void setLanguage(String mode) { switchLanguage("/api/mode", mode); }

    private void switchLanguage(String path, String mode) {
        say("Switching language…", null);
        toggles++;
        job(() -> {
            try {
                JSONObject r = call(path, mode == null ? new byte[0] : new JSONObject().put("mode", mode).toString()
                        .getBytes(StandardCharsets.UTF_8), "application/json", 30_000);
                if (r.optBoolean("ok")) {
                    applyStatus(r);
                    String lang = r.optString("language");
                    if (AUTO.equals(lang)) buzzAuto(); else if (isHebrew(lang)) buzzHebrew(); else buzzEnglish();
                    say("Active: " + r.optString("model"), null);
                } else {
                    buzzFail();
                    say(r.optString("error", "Couldn't switch language"), null);
                    refresh();
                }
            } catch (Exception e) {
                buzzFail();
                applyStatus(null);
                say(e instanceof Unpaired ? e.getMessage() : "Can't reach the PC", null);
            } finally {
                main.post(() -> toggles--);
            }
        });
    }

    interface Answer { void got(JSONObject reply, String problem); }
    /** Fetches the setup of the app and message keys, or with a body changes it. One of the two answers is null. */
    void keys(JSONObject body, Answer a) {
        control.execute(() -> {
            JSONObject r = null;
            String problem = null;
            try {
                r = call("/api/keys", body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8), "application/json", 10_000);
                if (!r.optBoolean("ok")) { problem = r.optString("error", "The PC reported a failure"); r = null; }
            } catch (Exception e) {
                problem = e instanceof Unpaired ? e.getMessage() : body == null ? "Can't reach the PC" : "No answer from the PC. It may not have been saved";
            }
            JSONObject reply = r;
            String why = problem;
            main.post(() -> a.got(reply, why));
        });
    }

    /** Enter from the button. Skipped if the dictation it was meant to send never got pasted. */
    void enter() {
        fixUntil = 0;
        boolean afterClip = sending > 0;
        job(() -> {
            if (afterClip && lastClipFailed) {
                buzzFail();
                say("Enter skipped: what came before it failed", null);
            } else {
                sendKey("enter", "Sent Enter");
            }
        });
    }

    void key(String action, String done) {
        fixUntil = 0;
        job(() -> sendKey(action, done)); }

    private void sendKey(String action, String done) {
        try {
            JSONObject r = call("/api/key", new JSONObject().put("action", action).toString()
                    .getBytes(StandardCharsets.UTF_8), "application/json", 10_000);
            boolean ok = r.optBoolean("ok");
            if (ok) buzz(20); else buzzFail();
            say(ok ? done : r.optString("error", "Failed"), null);
        } catch (Exception e) {
            buzzFail();
            say(e instanceof Unpaired ? e.getMessage() : "Can't reach the PC", null);
        }
    }

    // ---- network ----

    /** A connection for Live, already past the request. Not on the main thread. */
    SSLSocket openLive() throws Exception {
        loadPairing();
        URL u = new URL(base);
        SSLSocket s = (SSLSocket) tls.getSocketFactory().createSocket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(u.getHost(), u.getPort()), 3000);
            s.setSoTimeout(4000); // the PC says something every second
            s.startHandshake(); // only the pinned certificate gets through
            s.getOutputStream().write(("POST /api/live HTTP/1.1\r\nHost: " + u.getHost() + "\r\nX-Walkie-Token: " + token
                    + "\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return s;
        } catch (Exception e) {
            s.close();
            throw e;
        }
    }

    static final class Unpaired extends Exception {
        Unpaired(String m) { super(m); }
    }

    /** Reads the address, token and certificate that install.sh wrote. */
    private synchronized void loadPairing() throws Exception {
        if (tls != null) return;
        File cfg = new File(app.getFilesDir(), "pairing.json"), pem = new File(app.getFilesDir(), "cert.pem");
        if (!cfg.exists() || !pem.exists()) throw new Unpaired("Not paired: run install.sh on the PC");
        JSONObject j = new JSONObject(new String(Files.readAllBytes(cfg.toPath()), StandardCharsets.UTF_8));
        X509Certificate pinned;
        try (InputStream in = new FileInputStream(pem)) {
            pinned = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
        // Trust exactly this PC's certificate and nothing else.
        X509TrustManager only = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException {
                throw new CertificateException("unused");
            }
            @Override public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
                if (c.length == 0 || !pinned.equals(c[0])) throw new CertificateException("Not your PC's certificate");
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[] {only}, null);
        base = "https://" + j.getString("host") + ":" + j.getInt("port");
        token = j.getString("token");
        tls = ctx;
    }

    private JSONObject call(String path, byte[] body, String type, int timeout, String... headers) throws Exception {
        loadPairing();
        HttpsURLConnection c = (HttpsURLConnection) new URL(base + path).openConnection();
        try {
            c.setSSLSocketFactory(tls.getSocketFactory()); // hostname is still checked against the certificate
            c.setConnectTimeout(4000);
            c.setReadTimeout(timeout);
            c.setRequestProperty("X-Walkie-Token", token);
            for (int i = 0; i < headers.length; i += 2) c.setRequestProperty(headers[i], headers[i + 1]);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", type);
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream o = c.getOutputStream()) { o.write(body); }
            }
            int code = c.getResponseCode();
            if (code == 401) throw new Unpaired("PC rejected the pairing: run install.sh again");
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) throw new IOException("HTTP " + code);
            try (InputStream s = in) {
                return new JSONObject(new String(s.readAllBytes(), StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }

    // ---- haptics (accessibility usage, so they work while another app is in front) ----

    private void buzz(long ms) { vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)); }
    private void buzzFail() { failing = true; vibrate(VibrationEffect.createWaveform(new long[] {0, 120, 90, 120}, -1)); }
    static final String AUTO = "auto";
    private static String languageLabel(String lang) {
        return isHebrew(lang) ? " in Hebrew" : "en".equals(lang) ? " in English" : "";
    }
    static boolean isHebrew(String lang) { return "he".equals(lang) || "iw".equals(lang); }

    /** One pulse for English, two for Hebrew, short-long for Auto, one long if the language is unknown. */
    private void buzzListening() {
        String lang = language;
        if (lang == null) buzz(400);
        else if (AUTO.equals(lang)) vibrate(VibrationEffect.createWaveform(new long[] {0, 30, 70, 130}, -1));
        else if (isHebrew(lang)) vibrate(VibrationEffect.createWaveform(new long[] {0, 40, 90, 40}, -1));
        else buzz(40);
    }
    /** Commands: three quick ticks. */
    private void buzzCommand() { vibrate(VibrationEffect.createWaveform(new long[] {0, 25, 55, 25, 55, 25}, -1)); }
    /** "Are you sure?": long, short, long. */
    private void buzzAsk() { vibrate(VibrationEffect.createWaveform(new long[] {0, 220, 90, 60, 90, 220}, -1)); }
    private void buzzAuto() { vibrate(VibrationEffect.createWaveform(new long[] {0, 60, 90, 300}, -1)); } // short, long
    private void buzzEnglish() { buzz(300); } // one long
    private void buzzHebrew() { vibrate(VibrationEffect.createWaveform(new long[] {0, 50, 70, 50, 70, 50}, -1)); } // three quick
    /** For the window bar and the pad, to be told apart without looking. */
    void feel(int what) {
        if (what == WindowBar.TICK) vibrate(VibrationEffect.createOneShot(12, 120));
        else if (what == WindowBar.END) buzz(70);
        else if (what == WindowBar.SPACE) vibrate(VibrationEffect.createWaveform(new long[] {0, 18, 60, 18}, -1));
        else buzz(35);
    }
    private void vibrate(VibrationEffect e) {
        app.getSystemService(Vibrator.class).vibrate(e,
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY));
    }
}
