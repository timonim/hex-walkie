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
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/** Push-to-talk: the Bixby button ("Assist" on LineageOS) dictates, Volume Down gives commands. */
public class ButtonService extends AccessibilityService {
    static final int BIXBY_SCAN_CODE = 703, VOLUME_DOWN_SCAN_CODE = 114, VOLUME_UP_SCAN_CODE = 115;
    static volatile boolean running;
    /** Reading the button through root, so it works with the screen off. */
    static volatile boolean rootActive;

    private final Handler main = new Handler(Looper.getMainLooper());
    private RootButton root;

    // Without root the release never arrives once the screen is off, so finish the recording then.
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (!rootActive) lostButton(); }
    };

    @Override protected void onServiceConnected() {
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        running = true;
        root = new RootButton(new RootButton.Listener() {
            @Override public void onButton(int code, boolean down) {
                main.post(() -> { if (code == BIXBY_SCAN_CODE) press(down); else if (code == VOLUME_UP_SCAN_CODE) volumeUp(down); else volumeDown(down); });
            }
            @Override public void onActive(boolean active) {
                main.post(() -> {
                    rootActive = active;
                    if (!active) lostButton();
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
                .setContentTitle("Hold Bixby to dictate, Volume Down for commands")
                .setContentText("Bixby: tap for Enter, twice for language, three times for the touchpad").setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, TouchActivity.class),
                        PendingIntent.FLAG_IMMUTABLE)).build();
        try {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (RuntimeException e) {
            Log.w("HexWalkie", "foreground", e);
        }
        return START_NOT_STICKY;
    }

    // Hold: talk. Tap: Enter. Double tap: switch language. Triple tap: open the touchpad. Main thread only.
    private static final int DOUBLE_TAP_MS = 350;
    private boolean pressed, talking;
    private int taps;
    private long pressedAt;
    /** Also when a hold follows: a tap and then speech is Enter, then speech. */
    private final Runnable tapsDone = () -> {
        int n = taps;
        taps = 0;
        if (n == 1) Walkie.get(this).enter();
        else if (n == 2) Walkie.get(this).toggleLanguage();
    };

    private void press(boolean down) {
        if (down == pressed) return;
        pressed = down;
        Walkie w = Walkie.get(this);
        if (down) {
            talking = w.start(false); // right away, so no speech is missed while finding out if this is a tap
            if (!talking) return;
            pressedAt = SystemClock.uptimeMillis();
            main.removeCallbacks(tapsDone);
            main.postDelayed(tapsDone, Walkie.HOLD_MS);
            return;
        }
        if (!talking) return; // a command was being recorded, or the mic isn't allowed
        main.removeCallbacks(tapsDone);
        if (SystemClock.uptimeMillis() - pressedAt >= Walkie.HOLD_MS) {
            tapsDone.run();
            w.stop();
            return;
        }
        w.discard();
        if (++taps < 3) {
            main.postDelayed(tapsDone, DOUBLE_TAP_MS);
        } else {
            taps = 0;
            w.feel(WindowBar.HOLD);
            startActivity(new Intent(this, TouchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    // Hold: command. Tap: confirm if a command asks for it, else what the button normally does.
    private boolean volumePressed, commanding, volumeTaken;
    private long volumeAt;

    private void volumeDown(boolean down) {
        if (down == volumePressed) return;
        volumePressed = down;
        Walkie w = Walkie.get(this);
        if (down) {
            volumeAt = SystemClock.uptimeMillis();
            commanding = !inCall() && w.start(true);
            return;
        }
        boolean held = SystemClock.uptimeMillis() - volumeAt >= Walkie.HOLD_MS;
        if (commanding && held) w.stop();
        else if (commanding) w.discard();
        if (!held) {
            if (w.asking()) w.confirm();
            else if (volumeTaken) getSystemService(AudioManager.class).adjustSuggestedStreamVolume(
                    AudioManager.ADJUST_LOWER, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
        }
        commanding = false;
    }

    // On the touchpad screen only: held, the thumb slides the PC's windows. A tap still raises the volume.
    private boolean upPressed, upTaken;
    private long upAt;

    private void volumeUp(boolean down) {
        if (down == upPressed) return;
        upPressed = down;
        TouchActivity pad = TouchActivity.front;
        if (down) upAt = SystemClock.uptimeMillis();
        boolean used = pad != null && pad.chord(down);
        if (!down && upTaken && !used && SystemClock.uptimeMillis() - upAt < 500)
            getSystemService(AudioManager.class).adjustSuggestedStreamVolume(
                    AudioManager.ADJUST_RAISE, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
    }

    private boolean inCall() { return getSystemService(AudioManager.class).getMode() != AudioManager.MODE_NORMAL; }

    /** The release may never arrive. Send what was said, but never treat it as a tap. */
    private void lostButton() {
        main.removeCallbacks(tapsDone);
        taps = 0;
        if (TouchActivity.front != null) TouchActivity.front.chord(false);
        pressed = upPressed = talking = volumePressed = commanding = false;
        Walkie.get(this).stop();
    }

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getScanCode() == VOLUME_DOWN_SCAN_CODE) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            if (e.getRepeatCount() == 0 && down) volumeTaken = !inCall(); // in a call it stays a volume button
            boolean taken = volumeTaken;
            if (!rootActive && taken && e.getRepeatCount() == 0) volumeDown(down);
            return taken;
        }
        if (e.getScanCode() == VOLUME_UP_SCAN_CODE) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            if (down && e.getRepeatCount() == 0) upTaken = TouchActivity.front != null && !inCall();
            boolean taken = upTaken;
            if (!rootActive && taken && e.getRepeatCount() == 0) volumeUp(down);
            return taken;
        }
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
        lostButton();
        Walkie.get(this).changed();
        return false;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
}
