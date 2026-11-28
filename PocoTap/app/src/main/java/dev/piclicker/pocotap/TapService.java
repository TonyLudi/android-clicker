package dev.piclicker.pocotap;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Path;
import android.graphics.Point;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.Process;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

public class TapService extends AccessibilityService {
    private static final long SCHEDULED_GRACE_MS = 250;
    private static final long REHEARSAL_GRACE_MS = 5_000;
    private static final long FINAL_WINDOW_MS = 3;
    private static final long TOUCH_DURATION_MS = 20;
    static TapService connected;
    volatile String status = "Ready";
    private long lastRequestedTarget;

    private final HandlerThread worker = new HandlerThread("POCO tap timer",
            Process.THREAD_PRIORITY_FOREGROUND);
    private Handler timer;
    private CountdownAudio cues;
    private final Runnable check = this::checkTime;
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            synchronized (TapService.this) {
                if (pending != null) cancel("Cancelled when the screen turned off.");
                else ClipService.cancel();
            }
        }
    };
    private GestureDescription pending;
    private boolean sending;
    private long target;
    private long graceMs;
    private int rotation;

    @Override public void onCreate() {
        super.onCreate();
        worker.start();
        timer = new Handler(worker.getLooper());
        cues = new CountdownAudio(getApplicationContext());
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        if (connected != this) {
            registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
            connected = this;
        }
    }

    private Display display() {
        return getSystemService(WindowManager.class).getDefaultDisplay();
    }

    synchronized void arm(int left, int top, int right, int bottom, long target, boolean rehearsal) {
        if (sending) throw new IllegalStateException("A tap is already being sent.");
        Point size = new Point();
        display().getRealSize(size);
        if (left < 0 || right >= size.x || top < 0 || bottom >= size.y) {
            throw new IllegalArgumentException("Enter X from 0 to " + (size.x - 1)
                    + " and Y from 0 to " + (size.y - 1) + ".");
        }
        if (right < left || bottom < top) {
            throw new IllegalArgumentException("Enter the top-left corner first and the bottom-right corner second.");
        }
        ClipService.cancel();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int x = random.nextInt(left, right + 1);
        int y = random.nextInt(top, bottom + 1);
        timer.removeCallbacks(check);
        Path point = new Path();
        point.moveTo(x, y);
        pending = new GestureDescription.Builder().addStroke(
                new GestureDescription.StrokeDescription(point, 0, TOUCH_DURATION_MS)).build();
        this.target = target;
        lastRequestedTarget = 0;
        graceMs = rehearsal ? REHEARSAL_GRACE_MS : SCHEDULED_GRACE_MS;
        rotation = display().getRotation();
        status = "Armed for " + TapTime.display(target) + " at (" + x + ", " + y + ")"
                + (rehearsal ? ". Rehearsal allows up to 5 seconds of delay." : "");
        timer.post(check);
        cues.arm(target);
    }

    synchronized void cancel(String message) {
        ClipService.cancel();
        clearTimer(message);
    }

    private void clearTimer(String message) {
        timer.removeCallbacks(check);
        pending = null;
        cues.cancel();
        if (!sending) status = message;
    }

    synchronized boolean submitted(long targetTime) {
        return lastRequestedTarget == targetTime;
    }

    synchronized boolean waitingOrSending() {
        return pending != null || sending;
    }

    private synchronized void checkTime() {
        if (pending == null) return;
        // Observe wall-clock corrections while waiting. Sleep until just before the target.
        long remaining = target - System.currentTimeMillis();
        if (remaining > FINAL_WINDOW_MS) {
            timer.postDelayed(check, Math.min(remaining - FINAL_WINDOW_MS, 1000));
            return;
        }
        if (!getSystemService(PowerManager.class).isInteractive()
                || getSystemService(KeyguardManager.class).isKeyguardLocked()
                || rotation != display().getRotation()) {
            cancel("Tap skipped. Check the screen lock and orientation.");
            return;
        }

        // Only the final few milliseconds use a spin. Bound it even if wall time jumps back.
        long stop = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FINAL_WINDOW_MS);
        long sent = System.currentTimeMillis();
        while (sent < target && System.nanoTime() < stop) {
            sent = System.currentTimeMillis();
        }
        if (sent < target) {
            timer.post(check);
            return;
        }
        final long lateMs = sent - target;
        if (lateMs > graceMs) {
            clearTimer("Tap skipped. Timer was " + lateMs + " ms late (limit " + graceMs + " ms).");
            return;
        }
        GestureDescription gesture = pending;
        pending = null;
        sending = true;
        final long requestedAt = sent;
        if (!dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gesture) {
                finish("Gesture completed. Requested at " + TapTime.display(requestedAt)
                        + " (" + lateMs + " ms after target).");
            }
            @Override public void onCancelled(GestureDescription gesture) {
                finish("Android cancelled the gesture.");
            }
        }, timer)) {
            finish("Android declined the gesture.");
        } else {
            lastRequestedTarget = target;
            status = "Sending tap…";
        }
    }

    private synchronized void finish(String message) {
        sending = false;
        status = message;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() { cancel("Interrupted. Timer cleared."); }
    @Override public void onDestroy() {
        cancel("Service stopped.");
        if (connected == this) {
            unregisterReceiver(screenOff);
            connected = null;
        }
        worker.quitSafely();
        cues.close();
        super.onDestroy();
    }
}
