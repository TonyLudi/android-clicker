package dev.piclicker.pocotap;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.HandlerThread;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

// Audio calls run on a separate queue so the gesture timer never waits for speech.
final class CountdownAudio {
    static final int FIRST_SECOND = 10;
    static final int MAX_CUE_LATENESS_MS = 150;
    private final HandlerThread thread = new HandlerThread("POCO countdown audio");
    private final Handler audio;
    private final Runnable tick = this::playDueCue;
    private TextToSpeech speech;
    private boolean canSpeak;
    private ToneGenerator tones;
    private long target;
    private int nextSecond;

    CountdownAudio(Context context) {
        thread.start();
        audio = new Handler(thread.getLooper());
        audio.post(() -> {
            // Some devices temporarily lack an available audio output.
            try {
                tones = new ToneGenerator(AudioManager.STREAM_MUSIC, 85);
            } catch (RuntimeException unavailable) {
                android.util.Log.w("PocoTap", "Could not open countdown tone output", unavailable);
            }
            speech = new TextToSpeech(context, result -> audio.post(() -> {
                if (speech == null || result != TextToSpeech.SUCCESS) return;
                canSpeak = speech.setLanguage(Locale.ENGLISH) >= TextToSpeech.LANG_AVAILABLE;
                speech.setSpeechRate(1.25f);
                speech.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            }));
        });
    }

    void arm(long targetTime) {
        audio.post(() -> {
            stopPlayback();
            target = targetTime;
            nextSecond = FIRST_SECOND;
            playDueCue();
        });
    }

    // Skip elapsed count words instead of playing a backlog after a delayed wake-up.
    static int nextCue(long remainingMs, int next) {
        while (next >= 0 && remainingMs < next * 1000L - MAX_CUE_LATENESS_MS) next--;
        return next;
    }

    private void playDueCue() {
        long remaining = target - System.currentTimeMillis();
        nextSecond = nextCue(remaining, nextSecond);
        if (nextSecond < 0) {
            if (canSpeak) speech.stop();
            return;
        }
        long wait = remaining - nextSecond * 1000L;
        if (wait > 0) {
            // Recheck wall time periodically so clock corrections also apply to the cues.
            audio.postDelayed(tick, Math.min(wait, 1000));
            return;
        }
        int second = nextSecond--;
        if (second == 0) {
            if (tones != null) tones.startTone(ToneGenerator.TONE_PROP_ACK, 100);
            if (canSpeak) speech.stop();
            return;
        }
        if (!canSpeak || speech.speak(Integer.toString(second), TextToSpeech.QUEUE_FLUSH,
                null, "count-" + second) == TextToSpeech.ERROR) {
            if (tones != null) tones.startTone(ToneGenerator.TONE_PROP_BEEP, 35);
        }
        audio.post(tick);
    }

    void cancel() {
        audio.post(this::stopPlayback);
    }

    private void stopPlayback() {
        audio.removeCallbacks(tick);
        nextSecond = -1;
        if (canSpeak) speech.stop();
        if (tones != null) tones.stopTone();
    }

    void close() {
        audio.post(() -> {
            stopPlayback();
            if (speech != null) speech.shutdown();
            speech = null;
            if (tones != null) tones.release();
            thread.quitSafely();
        });
    }
}
