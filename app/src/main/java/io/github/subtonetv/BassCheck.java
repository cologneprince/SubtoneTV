package io.github.subtonetv;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.audiofx.AudioEffect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** User-initiated, local listening check. Call start and stop on the UI thread. */
public final class BassCheck {
    public interface Listener {
        void onCheck(boolean playing, String message);
    }

    private static final String TAG = "SubtoneCheck";
    // Serialize teardown and restart even across Activity recreation. Reclaim the idle thread.
    private static final Executor WORKER = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), runnable -> new Thread(runnable, "SubtoneCheck"));
    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Playback current;

    public BassCheck(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void start() {
        if (current != null) return;
        Playback playback = new Playback();
        current = playback;
        listener.onCheck(true, "Подготовка сигнала…");
        WORKER.execute(playback);
    }

    public void stop() {
        if (current != null) finish(current, "Проверка остановлена");
    }

    private void finish(Playback playback, String message) {
        if (current != playback) return;
        current = null;
        listener.onCheck(false, message);
    }

    private void sessionEvent(String action, int session) {
        String name = context.getPackageName();
        context.sendBroadcast(new Intent(action).setPackage(name)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, session)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, name)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC));
    }

    private final class Playback implements Runnable {
        @Override public void run() {
            if (current != this) return;
            try {
                String message = play();
                main.post(() -> finish(this, message));
            } catch (RuntimeException failure) {
                Log.w(TAG, "Listening check failed", failure);
                main.post(() -> finish(this, "Не удалось воспроизвести сигнал"));
            }
        }

        private String play() {
            short[] pcm = Signal.render();
            if (current != this) return "";
            AudioManager audio = context.getSystemService(AudioManager.class);
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
            AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(change -> {
                        if (change < 0) finish(this, "Проверка прервана");
                    }, main).build();
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(Signal.RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(pcm.length * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC).build();
            try {
                if (track.write(pcm, 0, pcm.length) != pcm.length) {
                    throw new IllegalStateException("Incomplete static audio buffer");
                }
                if (current != this) return "";
                if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    return "Аудиовыход занят";
                }
                try {
                    return playSession(track);
                } finally {
                    audio.abandonAudioFocusRequest(focus);
                }
            } finally {
                track.release();
            }
        }

        private String playSession(AudioTrack track) {
            int session = track.getAudioSessionId();
            sessionEvent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION, session);
            try {
                if (current != this) return "";
                track.play();
                String result = monitor(track);
                track.pause();
                return result;
            } finally {
                sessionEvent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION, session);
            }
        }

        private String monitor(AudioTrack track) {
            int last = -1;
            long deadline = SystemClock.elapsedRealtime() + 7000;
            while (current == this) {
                int frame = track.getPlaybackHeadPosition();
                if (frame >= Signal.FRAMES) return "Проверка завершена";
                if (SystemClock.elapsedRealtime() >= deadline) return "Воспроизведение прервано";
                int hz = Signal.frequencyAt(frame);
                if (hz != last) {
                    last = hz;
                    main.post(() -> {
                        if (current == this) listener.onCheck(true, "Проверка · " + hz + " Гц");
                    });
                }
                SystemClock.sleep(30);
            }
            return "";
        }
    }

    static final class Signal {
        static final int RATE = 48000;
        static final int FRAMES = RATE * 5;
        private static final int LEAD = RATE / 2; // Allow the session effect to attach.
        private static final int PERIOD = RATE * 3 / 2;
        private static final int LENGTH = RATE * 6 / 5;
        private static final int FADE = RATE * 3 / 20;
        private static final int PEAK = 1400; // -27.4 dBFS before any effects.

        static int frequencyAt(int frame) {
            return 50 + 20 * Math.min(2, Math.max(0, frame - LEAD) / PERIOD);
        }

        static short[] render() {
            short[] pcm = new short[FRAMES * 2];
            for (int start = LEAD; start < FRAMES; start += PERIOD) {
                double phaseStep = 2 * Math.PI * frequencyAt(start) / RATE;
                for (int i = 0; i < LENGTH; i++) {
                    int distance = Math.min(i, LENGTH - 1 - i);
                    double envelope = distance >= FADE ? 1
                            : 0.5 - 0.5 * Math.cos(Math.PI * distance / FADE);
                    short sample = (short) Math.round(PEAK * envelope * Math.sin(phaseStep * i));
                    int offset = (start + i) * 2;
                    pcm[offset] = pcm[offset + 1] = sample;
                }
            }
            return pcm;
        }
    }
}
