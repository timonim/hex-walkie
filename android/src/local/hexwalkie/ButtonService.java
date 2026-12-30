package local.hexwalkie;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/** Turns the Bixby button (scan code 703, "Assist" on LineageOS) into push-to-talk. */
public class ButtonService extends AccessibilityService {
    static final int BIXBY_SCAN_CODE = 703;
    static volatile boolean running;
    /** Reading the button through root, so it works with the screen off. */
    static volatile boolean rootActive;

    private final Handler main = new Handler(Looper.getMainLooper());
    private RootButton root;

    // Without root the release never arrives once the screen is off, so finish the recording then.
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (!rootActive) Walkie.get(c).stop(); }
    };

    @Override protected void onServiceConnected() {
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        running = true;
        root = new RootButton(new RootButton.Listener() {
            @Override public void onButton(boolean down) { main.post(() -> press(down)); }
            @Override public void onActive(boolean active) {
                main.post(() -> {
                    rootActive = active;
                    if (!active) Walkie.get(ButtonService.this).stop(); // the release would be missed
                    Walkie.get(ButtonService.this).changed();
                });
            }
        });
        root.start();
        // Android only allows the mic with the screen off to a foreground service.
        try {
            startForegroundService(new Intent(this, ButtonService.class));
        } catch (RuntimeException e) {
            Log.w("HexWalkie", "foreground", e);
        }
        Walkie.get(this).changed();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("ready", "Push-to-talk ready", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "ready").setSmallIcon(R.drawable.icon)
                .setContentTitle("Hold the Bixby button to talk").setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE)).build();
        try {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (RuntimeException e) {
            Log.w("HexWalkie", "foreground", e);
        }
        return START_NOT_STICKY;
    }

    private void press(boolean down) {
        if (down) Walkie.get(this).start(); else Walkie.get(this).stop();
    }

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getScanCode() != BIXBY_SCAN_CODE) return false;
        if (!rootActive && e.getRepeatCount() == 0) press(e.getAction() == KeyEvent.ACTION_DOWN);
        return true;
    }

    @Override public boolean onUnbind(Intent i) {
        if (running) unregisterReceiver(screenOff);
        if (root != null) root.close();
        running = false;
        rootActive = false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        Walkie.get(this).stop();
        Walkie.get(this).changed();
        return false;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
}
