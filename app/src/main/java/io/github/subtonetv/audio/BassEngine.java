package io.github.subtonetv.audio;

import androidx.annotation.RequiresApi;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Equalizer;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

/**
 * One instance per audio session, confined to the service's worker thread.
 * Session zero is a deprecated best-effort route. Successful readback proves that
 * Android accepted the effect settings, not that a particular player uses this mix.
 */
public final class BassEngine implements AutoCloseable {
    private static final String TAG = "SubtoneAudio";
    // Defer to an existing player or system effect with normal priority.
    private static final int PRIORITY = -1;
    private Driver<?> driver;
    private int session = -1;

    public static final class Result {
        public final boolean active;
        public final String mode;
        public final String detail;
        /** Relative bass gain from the effect settings, not a meter reading. */
        public final float gainDb;
        public final int frequencyHz;

        private Result(String mode, String detail, float gainDb, int frequencyHz) {
            this.active = gainDb > 0;
            this.mode = mode;
            this.detail = detail;
            this.gainDb = gainDb;
            this.frequencyHz = frequencyHz;
        }
    }

    public Result apply(int sessionId, int gainDb, int cutoffHz) {
        if (gainDb == 0) return stop("Усиление выключено");
        if (sessionId < 0 || gainDb < 0 || gainDb > BassCurve.MAX_GAIN_DB
                || cutoffHz < BassCurve.MIN_HZ || cutoffHz > BassCurve.MAX_HZ) {
            return stop("Недопустимые параметры звука");
        }
        if (session != sessionId) close();
        session = sessionId;
        BassCurve target = new BassCurve(gainDb, cutoffHz);
        try {
            if (Build.VERSION.SDK_INT >= 28 && !(driver instanceof GraphicEq)) {
                try {
                    if (driver == null) driver = new Dynamics(sessionId, cutoffHz);
                    return driver.apply(target);
                } catch (BusyException busy) {
                    throw busy;
                } catch (RuntimeException failure) {
                    Log.w(TAG, "DynamicsProcessing unavailable, trying Equalizer", failure);
                    release();
                }
            }
            if (driver == null) driver = new GraphicEq(sessionId);
            return driver.apply(target);
        } catch (BusyException busy) {
            return stop("Звуковым эффектом управляет другое приложение");
        } catch (RuntimeException failure) {
            Log.w(TAG, "Audio effect unavailable", failure);
            return stop(sessionId == 0 ? "Телевизор не разрешил обработку общего звука"
                    : "Обработка аудиосессии недоступна");
        }
    }

    public boolean isActive() {
        if (driver == null) return false;
        try {
            return driver.effect.hasControl() && driver.effect.getEnabled();
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot query audio effect", failure);
            return false;
        }
    }

    private Result stop(String reason) {
        close();
        return new Result("Off", reason, 0, 0);
    }

    private void release() {
        if (driver != null) {
            driver.release();
            driver = null;
        }
    }

    @Override public void close() {
        release();
        session = -1;
    }

    private static final class BusyException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
    }

    private abstract static class Driver<T extends AudioEffect> {
        final T effect;
        private BassCurve current;

        Driver(T effect) { this.effect = effect; }

        void prepare() {}
        abstract void write(BassCurve from, BassCurve to);
        abstract Result verify(BassCurve target);
        void restore() {}

        private void requireControl() {
            if (!effect.hasControl()) throw new BusyException();
        }

        Result apply(BassCurve target) {
            requireControl();
            boolean starting = current == null;
            if (starting) {
                if (effect.getEnabled()) throw new BusyException();
                prepare();
                current = new BassCurve(0, target.cutoffHz);
            } else if (!effect.getEnabled()) {
                throw new BusyException();
            }
            BassCurve start = current;
            float change = Math.max(Math.abs(target.gainDb - start.gainDb),
                    Math.abs(start.cutoffHz - target.cutoffHz) / 20f);
            int steps = Math.max(1, Math.min(5, (int) Math.ceil(change)));
            for (int i = 1; i <= steps; i++) {
                if (i > 1) SystemClock.sleep(12);
                requireControl();
                BassCurve next = start.towards(target, i, steps);
                write(current, next);
                current = next;
                if (starting && i == 1) {
                    verify(next);
                    requireControl();
                    if (effect.setEnabled(true) != AudioEffect.SUCCESS) {
                        throw new IllegalStateException("Enable failed");
                    }
                }
            }
            Result result = verify(target);
            requireControl();
            if (!effect.getEnabled()) throw new IllegalStateException("Effect disabled");
            return result;
        }

        void release() {
            try {
                // Never change the state of another client's engine.
                if (current != null && effect.hasControl()) {
                    if (effect.setEnabled(false) != AudioEffect.SUCCESS) {
                        Log.w(TAG, "Disable failed, releasing effect");
                    }
                    if (effect.hasControl()) restore();
                }
            } catch (RuntimeException failure) {
                Log.w(TAG, "Audio effect reset failed", failure);
            } finally {
                try {
                    effect.release();
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Audio effect release failed", failure);
                }
            }
        }
    }

    @RequiresApi(28)
    private static final class Dynamics extends Driver<DynamicsProcessing> {
        private static final float THRESHOLD_DB = -3f;
        private static final float RATIO = 20f;
        private static final float ATTACK_MS = 1f;
        private static final float RELEASE_MS = 140f;

        Dynamics(int session, int cutoffHz) {
            super(new DynamicsProcessing(PRIORITY, session, configuration(cutoffHz)));
        }

        private static DynamicsProcessing.Config configuration(int cutoffHz) {
            BassCurve flat = new BassCurve(0, cutoffHz);
            DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, BassCurve.BANDS);
            for (int b = 0; b < BassCurve.BANDS; b++) {
                eq.setBand(b, new DynamicsProcessing.EqBand(true, flat.edge(b), 0));
            }
            // Shared link group preserves the balance between channels. The API
            // adapts the two identical template channels to the actual mixer.
            DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(
                    true, true, 0, ATTACK_MS, RELEASE_MS, RATIO, THRESHOLD_DB, 0f);
            return new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    true, BassCurve.BANDS, false, 0, false, 0, true)
                    .setPreferredFrameDuration(32f)
                    .setInputGainAllChannelsTo(0f)
                    .setPreEqAllChannelsTo(eq)
                    .setLimiterAllChannelsTo(limiter)
                    .build();
        }

        @Override void write(BassCurve from, BassCurve to) {
            // Attenuate before adding gain, and undo attenuation only after a cut.
            if (to.inputDb < from.inputDb) {
                effect.setInputGainAllChannelsTo(to.inputDb);
                // Some devices silently ignore unsupported parameter writes.
                int channels = effect.getChannelCount();
                for (int ch = 0; ch < channels; ch++) {
                    if (!near(effect.getInputGainByChannelIndex(ch), to.inputDb)) {
                        throw new IllegalStateException("Input attenuation not applied");
                    }
                }
            }
            // Move the outer edge first when widening to keep edges ordered.
            for (int i = 1; i <= 3; i++) {
                int band = to.cutoffHz > from.cutoffHz ? 4 - i : i;
                effect.setPreEqBandAllChannelsTo(band, new DynamicsProcessing.EqBand(
                        true, to.edge(band), to.boost(band)));
            }
            if (to.inputDb > from.inputDb) effect.setInputGainAllChannelsTo(to.inputDb);
        }

        @Override Result verify(BassCurve target) {
            int channels = effect.getChannelCount();
            if (channels <= 0) throw new IllegalStateException("No channels");
            for (int ch = 0; ch < channels; ch++) {
                DynamicsProcessing.Limiter limiter = effect.getLimiterByChannelIndex(ch);
                DynamicsProcessing.Eq eq = effect.getPreEqByChannelIndex(ch);
                if (!eq.isInUse() || !eq.isEnabled() || eq.getBandCount() != BassCurve.BANDS
                        || !limiter.isInUse() || !limiter.isEnabled() || limiter.getLinkGroup() != 0
                        || !near(limiter.getThreshold(), THRESHOLD_DB)
                        || !near(limiter.getAttackTime(), ATTACK_MS)
                        || !near(limiter.getReleaseTime(), RELEASE_MS)
                        || !near(limiter.getRatio(), RATIO) || !near(limiter.getPostGain(), 0)
                        || !near(effect.getInputGainByChannelIndex(ch), target.inputDb)) {
                    throw new IllegalStateException("Unconfirmed channel settings");
                }
                for (int b = 0; b < BassCurve.BANDS; b++) {
                    DynamicsProcessing.EqBand band = eq.getBand(b);
                    if (!band.isEnabled() || !near(band.getCutoffFrequency(), target.edge(b))
                            || !near(band.getGain(), target.boost(b))) {
                        throw new IllegalStateException("Unconfirmed EQ settings");
                    }
                }
            }
            return new Result("DynamicsProcessing", "Эквалайзер и связанный лимитер",
                    target.gainDb, target.cutoffHz);
        }

        private static boolean near(float measured, float expected) {
            return Math.abs(measured - expected) < 0.1f;
        }
    }

    private static final class GraphicEq extends Driver<Equalizer> {
        private Equalizer.Settings original;
        private int[] centersHz;
        private short minMb;
        private short[] levels;

        GraphicEq(int session) { super(new Equalizer(PRIORITY, session)); }

        @Override void prepare() {
            short count = effect.getNumberOfBands();
            short[] range = effect.getBandLevelRange();
            if (count < 2 || count > 128 || range[1] < 0) {
                throw new IllegalStateException("Unsupported equalizer");
            }
            minMb = range[0];
            centersHz = new int[count];
            for (short i = 0; i < count; i++) {
                centersHz[i] = Math.round(effect.getCenterFreq(i) / 1000f);
            }
            original = effect.getProperties();
        }

        @Override void write(BassCurve from, BassCurve to) {
            short[] next = to.equalizerLevels(centersHz, minMb);
            for (short i = 0; i < next.length; i++) {
                if (levels == null || levels[i] != next[i]) effect.setBandLevel(i, next[i]);
            }
            levels = next;
        }

        @Override Result verify(BassCurve target) {
            int peak = Integer.MIN_VALUE;
            int bassHz = 0;
            int reference = 0;
            for (short i = 0; i < levels.length; i++) {
                int actual = effect.getBandLevel(i);
                if (actual > 0 || actual < -600 || Math.abs(actual - levels[i]) > 50) {
                    throw new IllegalStateException("Unexpected equalizer levels");
                }
                if (actual >= peak && centersHz[i] <= BassCurve.MAX_HZ) {
                    peak = actual;
                    bassHz = centersHz[i];
                }
                reference = actual;
            }
            if (peak <= reference || bassHz < 20) {
                throw new IllegalStateException("No relative bass gain");
            }
            return new Result("Equalizer", "Бас выделен ослаблением других частот",
                    (peak - reference) / 100f, bassHz);
        }

        @Override void restore() { effect.setProperties(original); }
    }
}
