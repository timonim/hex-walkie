package local.hexwalkie;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.json.JSONException;
import org.json.JSONObject;

/** The touchpad's open connection to the PC (live.py describes the messages). Reconnects by itself until closed. */
final class Live {
    /** Called on the main thread. */
    interface Listener {
        /** problem is null while connected. */
        void onConnection(boolean connected, String problem);
        /** The windows on the PC's current workspace, or null if unknown. */
        void onStrip(JSONObject strip);
        /** What the app key and the message key are called now, or null if that isn't known. */
        void onKeys(JSONObject keys);
        void onReply(JSONObject reply);
        void onError(String message);
    }

    private final Walkie walkie;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private volatile boolean closed, connected;
    private volatile SSLSocket socket;

    Live(Walkie w, Listener l) {
        walkie = w;
        listener = l;
        new Thread(this::run, "live").start();
    }

    void close() {
        closed = true;
        hangUp(socket);
    }

    // Nothing is queued while disconnected: late touches would land somewhere unexpected.
    void send(byte[] message) { if (connected) queue.add(message); }
    void key(int index, boolean down) { send(new byte[] {'K', (byte) index, (byte) (down ? 1 : 0)}); }
    void workspace(int index) { send(new byte[] {'W', (byte) index}); }
    void focus(String window) { send(text('F', window)); }
    /** Does what saying it would do. */
    void command(String text) { send(text('C', text)); }

    private static byte[] text(char kind, String s) {
        byte[] id = s.getBytes(StandardCharsets.UTF_8), m = new byte[id.length + 2];
        m[0] = (byte) kind;
        m[1] = (byte) id.length;
        System.arraycopy(id, 0, m, 2, id.length);
        return m;
    }

    private void run() {
        while (!closed) {
            String problem;
            try {
                problem = session();
            } catch (Walkie.Unpaired e) {
                problem = e.getMessage();
            } catch (Exception e) {
                Log.i("HexWalkie", "live: " + e);
                problem = "PC not reachable. Trying again…";
            }
            connected = false;
            hangUp(socket);
            if (closed) return;
            String p = problem;
            main.post(() -> { if (!closed) { listener.onConnection(false, p); listener.onStrip(null); } });
            try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
        }
    }

    /** Runs until the connection ends; returns why it was refused. */
    private String session() throws Exception {
        SSLSocket s = walkie.openLive();
        socket = s;
        if (closed) throw new IOException("closed");
        InputStream in = new BufferedInputStream(s.getInputStream());
        String status = line(in), h;
        int length = 0;
        while (!(h = line(in)).isEmpty())
            if (h.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(h.substring(15).trim());
        if (!status.contains(" 101")) {
            if (status.contains(" 401")) return "PC rejected the pairing: run install.sh again";
            return new JSONObject(new String(in.readNBytes(length), StandardCharsets.UTF_8)).optString("error", status);
        }
        queue.clear();
        connected = true;
        main.post(() -> { if (!closed) listener.onConnection(true, null); });
        Thread writer = new Thread(() -> write(s), "live-write");
        writer.start();
        try {
            while (!closed) receive(line(in));
        } finally {
            connected = false;
            writer.interrupt();
        }
        return null;
    }

    private void receive(String text) throws JSONException {
        JSONObject m = new JSONObject(text);
        if (m.has("strip")) { JSONObject strip = m.optJSONObject("strip"); main.post(() -> { if (!closed) listener.onStrip(strip); }); }
        if (m.has("keys")) { JSONObject k = m.optJSONObject("keys"); main.post(() -> { if (!closed) listener.onKeys(k); }); }
        if (m.has("reply")) { JSONObject r = m.optJSONObject("reply"); main.post(() -> { if (!closed && r != null) listener.onReply(r); }); }
        if (m.has("error")) { String e = m.optString("error"); main.post(() -> { if (!closed) listener.onError(e); }); }
    }

    private void write(SSLSocket s) {
        List<byte[]> batch = new ArrayList<>();
        try {
            OutputStream out = s.getOutputStream();
            while (connected && s == socket) {
                byte[] first = queue.poll(500, TimeUnit.MILLISECONDS);
                batch.clear();
                batch.add(first == null ? new byte[] {'P'} : first); // P: still here
                queue.drainTo(batch);
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                for (int i = 0; i + 1 < batch.size(); i++) if (joined(batch.get(i), batch.get(i + 1))) batch.set(i, new byte[0]);
                for (int i = 0; i < batch.size(); i++)
                    if (i + 1 == batch.size() || !sameFingers(batch.get(i), batch.get(i + 1))) b.write(batch.get(i));
                out.write(b.toByteArray());
                out.flush();
            }
        } catch (IOException | InterruptedException e) {
            hangUp(s);
        }
    }

    /** Adds a pointer move to the one after it, if both are that. */
    private static boolean joined(byte[] a, byte[] b) {
        if (a.length != 5 || b.length != 5 || a[0] != 'M' || b[0] != 'M') return false;
        int x = at(a, 1) + at(b, 1), y = at(a, 3) + at(b, 3);
        if (x != (short) x || y != (short) y) return false;
        b[1] = (byte) (x >> 8); b[2] = (byte) x; b[3] = (byte) (y >> 8); b[4] = (byte) y;
        return true;
    }
    private static int at(byte[] m, int i) { return (short) ((m[i] & 255) << 8 | m[i + 1] & 255); }

    /** When behind, only the latest position of the same fingers matters. */
    private static boolean sameFingers(byte[] a, byte[] b) {
        if (a.length == 0 || b.length == 0 || a[0] != 'T' || b[0] != 'T' || a[1] != b[1]) return false;
        for (int i = 2; i < a.length; i += 5) if (a[i] != b[i]) return false;
        return true;
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0) throw new IOException("connection closed");
            if (c != '\r') b.write(c);
        }
        return b.toString(StandardCharsets.UTF_8);
    }

    /** Off the main thread, as closing TLS writes to the network. */
    private static void hangUp(SSLSocket s) {
        if (s != null) new Thread(() -> { try { s.close(); } catch (IOException e) { /* gone already */ } }).start();
    }
}
