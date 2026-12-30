package local.hexwalkie;

import android.util.Log;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** With root, reads the buttons straight from the kernel, so it works with the screen off. */
final class RootButton extends Thread {
    interface Listener { void onButton(int code, boolean down); void onActive(boolean active); }

    // Raw events rather than getevent, whose output is buffered when piped.
    private static final String CMD = "for d in /sys/class/input/event*; do "
            + "[ \"$(cat $d/device/name)\" = gpio_keys ] && exec cat /dev/input/${d##*/}; done; exit 1";
    private static final int EVENT_SIZE = 24, EV_KEY = 1;

    private final Listener listener;
    private volatile Process process;
    private volatile boolean closed;

    RootButton(Listener l) { super("root-button"); listener = l; }

    @Override public void run() {
        // A few tries: su may be slow after boot, or waiting for the user to allow it.
        for (int failures = 0; failures < 5 && !closed; ) {
            if (read()) failures = 0; else failures++;
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
        }
    }

    /** Returns true if it had been working. */
    private boolean read() {
        boolean active = false;
        try {
            process = new ProcessBuilder("su", "-c", "echo ok; " + CMD).start();
            if (closed) process.destroy();
            DataInputStream in = new DataInputStream(process.getInputStream());
            byte[] hello = new byte[3];
            in.readFully(hello);
            active = true;
            listener.onActive(true);
            byte[] b = new byte[EVENT_SIZE];
            while (true) {
                in.readFully(b);
                ByteBuffer e = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
                int type = e.getShort(16), code = e.getShort(18), value = e.getInt(20);
                if (type == EV_KEY && value != 2 && (code == ButtonService.BIXBY_SCAN_CODE || code == ButtonService.VOLUME_DOWN_SCAN_CODE
                        || code == ButtonService.VOLUME_UP_SCAN_CODE))
                    listener.onButton(code, value == 1);
            }
        } catch (IOException e) {
            Log.i("HexWalkie", "root button: " + e);
        } finally {
            if (process != null) process.destroy();
            if (active) listener.onActive(false);
        }
        return active;
    }

    void close() {
        closed = true;
        interrupt();
        if (process != null) process.destroy();
    }
}
