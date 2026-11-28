package dev.piclicker.pocotap;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/** Each consent result is used once. All codec and storage operations use a separate queue. */
public final class ClipService extends Service {
    private static final String CHANNEL = "tap-clips";
    private static final int NOTICE = 51;
    private static final AtomicLong sequence = new AtomicLong();
    private static volatile long permitted;
    static volatile String status = "";
    private static volatile ClipService live;
    private HandlerThread thread;
    private Handler work;
    private Session current;

    static void schedule(Context context, long target, Intent consent) {
        long id = sequence.incrementAndGet();
        permitted = id;
        status = "Screen recording scheduled.";
        context.startForegroundService(new Intent(context, ClipService.class)
                .putExtra("id", id).putExtra("target", target).putExtra("consent", consent));
    }

    static void cancel() {
        permitted = 0;
        ClipService service = live;
        if (service != null) service.work.post(service::endRevokedSession);
    }

    private void endRevokedSession() {
        if (current != null && current.id != permitted) current.finish("Screen recording stopped.");
    }

    @Override public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("Tap clip recorder");
        thread.start();
        work = new Handler(thread.getLooper());
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Tap recordings", NotificationManager.IMPORTANCE_LOW));
        live = this;
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Smarter Player").setContentText(text).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notice = notification("Waiting for the scheduled recording");
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTICE, notice);
        }
        work.post(() -> {
            endRevokedSession();
            long id = intent == null ? 0 : intent.getLongExtra("id", 0);
            if (id == 0 || id != permitted) {
                stopSelf(startId);
                return;
            }
            current = new Session(id, startId, intent.getLongExtra("target", 0));
            current.open(intent.getParcelableExtra("consent"));
        });
        return START_NOT_STICKY;
    }

    private final class Session {
        final long id, target;
        final int startId;
        final Runnable tick = this::advance;
        MediaProjection projection;
        MediaRecorder recorder;
        VirtualDisplay display;
        Surface surface;
        Uri video;
        ParcelFileDescriptor descriptor;
        File legacyFile;
        String filename;
        boolean recording, ended;
        long endElapsed;
        final MediaProjection.Callback revoked = new MediaProjection.Callback() {
            @Override public void onStop() { finish("Android stopped screen sharing."); }
        };

        Session(long id, int startId, long target) {
            this.id = id;
            this.startId = startId;
            this.target = target;
        }

        void open(Intent consent) {
            try {
                projection = getSystemService(MediaProjectionManager.class)
                        .getMediaProjection(Activity.RESULT_OK, consent);
                if (projection == null) throw new IllegalStateException("Missing screen sharing permission");
                projection.registerCallback(revoked, work);
                advance();
            } catch (RuntimeException e) { failed(e); }
        }

        void advance() {
            if (ended) return;
            if (permitted != id) { finish("Recording cancelled."); return; }
            long now = System.currentTimeMillis();
            if (now >= target + ClipWindow.AFTER || (recording && SystemClock.elapsedRealtime() >= endElapsed)) {
                finish(recording ? "Recording finished." : "Missed recording window.");
                return;
            }
            try {
                if (display == null && now >= target - ClipWindow.PREPARE) prepare();
                now = System.currentTimeMillis();
                if (permitted != id || now >= target + ClipWindow.AFTER) {
                    finish("Recording window closed.");
                    return;
                }
                if (!recording && now >= target - ClipWindow.BEFORE && display != null) {
                    recorder.start();
                    recording = true;
                    endElapsed = SystemClock.elapsedRealtime() + Math.min(ClipWindow.BEFORE + ClipWindow.AFTER,
                            target + ClipWindow.AFTER - now);
                    display.setSurface(surface);
                    status = "Recording tap clip…";
                    getSystemService(NotificationManager.class).notify(NOTICE, notification(status));
                }
                long deadline = target + ClipWindow.AFTER;
                if (display == null) deadline = target - ClipWindow.PREPARE;
                else if (!recording) deadline = target - ClipWindow.BEFORE;
                long delay = ClipWindow.nextDelay(deadline, System.currentTimeMillis());
                if (recording) delay = Math.min(delay, ClipWindow.nextDelay(endElapsed, SystemClock.elapsedRealtime()));
                work.postDelayed(tick, delay);
            } catch (IOException | RuntimeException e) { failed(e); }
        }

        private void prepare() throws IOException {
            DisplayMetrics metrics = new DisplayMetrics();
            getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);
            double scale = Math.min(1, 1280.0 / Math.max(metrics.widthPixels, metrics.heightPixels));
            int width = Math.max(16, (int) (metrics.widthPixels * scale / 16) * 16);
            int height = Math.max(16, (int) (metrics.heightPixels * scale / 16) * 16);
            filename = "Tap-" + new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
                    .format(new Date(target)) + ".mp4";
            recorder = new MediaRecorder();
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(width, height);
            recorder.setVideoFrameRate(30);
            recorder.setVideoEncodingBitRate(4_000_000);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Smarter Player");
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                video = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
                if (video == null) throw new IOException("Cannot create video");
                descriptor = getContentResolver().openFileDescriptor(video, "rw");
                if (descriptor == null) throw new IOException("Cannot open video");
                recorder.setOutputFile(descriptor.getFileDescriptor());
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                if (dir == null) throw new IOException("No video storage");
                legacyFile = File.createTempFile("Tap-", ".mp4", dir);
                recorder.setOutputFile(legacyFile.getPath());
            }
            recorder.setOnErrorListener((r, what, extra) -> work.post(() -> finish("Video encoder stopped.")));
            recorder.prepare();
            surface = recorder.getSurface();
            // Prepare the display without a capture surface. Attach it at target minus five seconds.
            display = projection.createVirtualDisplay("Smarter Player clip", width, height, metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, work);
            if (display == null) throw new IOException("Cannot create recording display");
        }

        void failed(Exception e) {
            Log.w("SmarterPlayer", "Screen recording failed", e);
            finish("Screen recording failed. " + e.getClass().getSimpleName());
        }

        void finish(String reason) {
            if (ended) return;
            ended = true;
            work.removeCallbacks(tick);
            boolean usable = false;
            if (recording) {
                try { recorder.stop(); usable = true; }
                catch (RuntimeException e) { reason = "Clip was too short or could not be saved."; }
            }
            if (display != null) display.release();
            if (recorder != null) recorder.release();
            if (surface != null) surface.release();
            if (projection != null) {
                projection.unregisterCallback(revoked);
                projection.stop();
            }
            try {
                if (descriptor != null) descriptor.close();
                if (video != null && usable) {
                    ContentValues ready = new ContentValues();
                    ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    if (getContentResolver().update(video, ready, null, null) != 1) throw new IOException();
                    reason = "Clip saved in Movies/Smarter Player: " + filename;
                } else if (legacyFile != null && usable) {
                    reason = "Clip saved: " + legacyFile.getAbsolutePath();
                } else if (video != null) {
                    getContentResolver().delete(video, null, null);
                } else if (legacyFile != null) {
                    legacyFile.delete();
                }
            } catch (IOException | RuntimeException e) {
                Log.w("SmarterPlayer", "Could not finalize tap clip", e);
                reason = "Could not finalize the video file.";
            }
            if (permitted == id || permitted == 0) {
                status = reason;
                getSharedPreferences("coordinates", MODE_PRIVATE).edit().putString("lastClip", reason).apply();
            }
            if (current == this) current = null;
            stopSelf(startId);
        }
    }

    @Override public void onDestroy() {
        if (live == this) live = null;
        work.post(() -> {
            if (current != null) current.finish("Recording service stopped.");
            thread.quitSafely();
        });
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
