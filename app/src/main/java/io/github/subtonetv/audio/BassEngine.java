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
        /** Maximum requested boost confirmed by the effect, not a meter reading. */
        public final float gainDb;

        private Result(String mode, String detail, float gainDb) {
            this.active = gainDb > 0;
            this.mode = mode;
            this.detail = detail;
            this.gainDb = gainDb;
        }
    }

    public Result apply(int sessionId, int gainDb) {
        if (gainDb == 0) return stop("Усиление выключено");
        if (sessionId < 0 || gainDb < 0 || gainDb > BassCurve.MAX_GAIN_DB) {
            return stop("Недопустимые параметры звука");
        }
        if (session != sessionId) close();
        session = sessionId;
        BassCurve target = new BassCurve(gainDb);
        try {
            if (Build.VERSION.SDK_INT >= 28 && !(driver instanceof GraphicEq)) {
                try {
                    if (driver == null) driver = new Dynamics(sessionId);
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
        return new Result("Off", reason, 0);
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
        abstract void write(BassCurve to);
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
                current = new BassCurve(0);
            } else if (!effect.getEnabled()) {
                throw new BusyException();
            }
            BassCurve start = current;
            float change = Math.abs(target.gainDb - start.gainDb);
            int steps = Math.max(1, Math.min(5, (int) Math.ceil(change)));
            for (int i = 1; i <= steps; i++) {
                if (i > 1) SystemClock.sleep(12);
                requireControl();
                BassCurve next = start.towards(target, i, steps);
                write(next);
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
        private static final float LIMIT_DB = -3f;
        private static final float LIMIT_RATIO = 20f;
        private static final float LIMIT_ATTACK_MS = 1f, LIMIT_RELEASE_MS = 70f;
        private static final float BASS_ATTACK_MS = 4f, BASS_RELEASE_MS = 100f;
        private static final float GATE_DB = -90f;

        Dynamics(int session) {
            super(new DynamicsProcessing(PRIORITY, session, configuration()));
        }

        private static DynamicsProcessing.MbcBand band(BassCurve curve, int index) {
            // The boost is applied after the band detector. No pre-gain, no
            // expansion and no gating. Bands outside the bass region pass unchanged.
            return new DynamicsProcessing.MbcBand(true, BassCurve.edge(index),
                    BASS_ATTACK_MS, BASS_RELEASE_MS, curve.ratio(index), BassCurve.THRESHOLD_DB,
                    BassCurve.KNEE_DB, GATE_DB, 1f, 0f, curve.boost(index));
        }

        private static DynamicsProcessing.Config configuration() {
            BassCurve flat = new BassCurve(0);
            DynamicsProcessing.Mbc mbc = new DynamicsProcessing.Mbc(true, true, BassCurve.BANDS);
            for (int i = 0; i < BassCurve.BANDS; i++) mbc.setBand(i, band(flat, i));
            // Shared link group for residual full-band peaks only.
            DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(true, true,
                    0, LIMIT_ATTACK_MS, LIMIT_RELEASE_MS, LIMIT_RATIO, LIMIT_DB, 0f);
            return new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    false, 0, true, BassCurve.BANDS, false, 0, true)
                    .setPreferredFrameDuration(32f)
                    .setInputGainAllChannelsTo(BassCurve.INPUT_DB)
                    .setMbcAllChannelsTo(mbc)
                    .setLimiterAllChannelsTo(limiter)
                    .build();
        }

        @Override void write(BassCurve to) {
            for (int i = 1; i < BassCurve.BANDS - 1; i++) {
                effect.setMbcBandAllChannelsTo(i, band(to, i));
            }
        }

        @Override Result verify(BassCurve target) {
            int channels = effect.getChannelCount();
            if (channels <= 0) throw new IllegalStateException("No channels");
            for (int ch = 0; ch < channels; ch++) {
                DynamicsProcessing.Limiter limiter = effect.getLimiterByChannelIndex(ch);
                DynamicsProcessing.Mbc mbc = effect.getMbcByChannelIndex(ch);
                if (!mbc.isInUse() || !mbc.isEnabled() || mbc.getBandCount() != BassCurve.BANDS
                        || !limiter.isInUse() || !limiter.isEnabled() || limiter.getLinkGroup() != 0
                        || !near(limiter.getThreshold(), LIMIT_DB)
                        || !near(limiter.getAttackTime(), LIMIT_ATTACK_MS)
                        || !near(limiter.getReleaseTime(), LIMIT_RELEASE_MS)
                        || !near(limiter.getRatio(), LIMIT_RATIO) || !near(limiter.getPostGain(), 0)
                        || !near(effect.getInputGainByChannelIndex(ch), BassCurve.INPUT_DB)) {
                    throw new IllegalStateException("Unconfirmed channel settings");
                }
                for (int i = 0; i < BassCurve.BANDS; i++) {
                    DynamicsProcessing.MbcBand actual = mbc.getBand(i);
                    if (!actual.isEnabled() || !near(actual.getCutoffFrequency(), BassCurve.edge(i))
                            || !near(actual.getAttackTime(), BASS_ATTACK_MS)
                            || !near(actual.getReleaseTime(), BASS_RELEASE_MS)
                            || !near(actual.getThreshold(), BassCurve.THRESHOLD_DB)
                            || !near(actual.getRatio(), target.ratio(i))
                            || !near(actual.getKneeWidth(), BassCurve.KNEE_DB)
                            || !near(actual.getExpanderRatio(), 1f)
                            || !near(actual.getNoiseGateThreshold(), GATE_DB)
                            || !near(actual.getPreGain(), 0f)
                            || !near(actual.getPostGain(), target.boost(i))) {
                        throw new IllegalStateException("Unconfirmed multiband settings");
                    }
                }
            }
            return new Result("DynamicsProcessing", "Динамическое усиление баса", target.gainDb);
        }

        private static boolean near(float measured, float expected) {
            return Math.abs(measured - expected) < 0.1f;
        }
    }

    private static final class GraphicEq extends Driver<Equalizer> {
        private Equalizer.Settings original;
        private int[] centersHz;
        private short maxMb;
        private short[] levels;

        GraphicEq(int session) { super(new Equalizer(PRIORITY, session)); }

        @Override void prepare() {
            short count = effect.getNumberOfBands();
            short[] range = effect.getBandLevelRange();
            if (count < 2 || count > 128 || range[0] > 0 || range[1] <= 0) {
                throw new IllegalStateException("Unsupported equalizer");
            }
            maxMb = range[1];
            centersHz = new int[count];
            for (short i = 0; i < count; i++) {
                centersHz[i] = Math.round(effect.getCenterFreq(i) / 1000f);
            }
            original = effect.getProperties();
        }

        @Override void write(BassCurve to) {
            short[] next = to.equalizerLevels(centersHz, maxMb);
            for (short i = 0; i < next.length; i++) {
                if (levels == null || levels[i] != next[i]) effect.setBandLevel(i, next[i]);
            }
            levels = next;
        }

        @Override Result verify(BassCurve target) {
            int peak = 0;
            for (short i = 0; i < levels.length; i++) {
                int actual = effect.getBandLevel(i);
                if (actual < 0 || actual > BassCurve.EQ_LIMIT_MB
                        || (levels[i] == 0 && actual != 0)
                        || Math.abs(actual - levels[i]) > 50) {
                    throw new IllegalStateException("Unexpected equalizer levels");
                }
                peak = Math.max(peak, actual);
            }
            if (peak == 0) throw new IllegalStateException("No usable bass gain");
            return new Result("Equalizer", "Системный эквалайзер", peak / 100f);
        }

        @Override void restore() { effect.setProperties(original); }
    }
}
