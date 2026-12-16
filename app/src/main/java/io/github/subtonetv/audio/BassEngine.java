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
 * Session zero is reserved for static PreEQ or PostEQ. Successful readback proves that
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
        EqPath path = driver == null ? EqPath.first(Build.VERSION.SDK_INT, sessionId) : driver.path;
        while (path != EqPath.NONE) {
            try {
                if (driver == null) {
                    if (path == EqPath.GRAPHIC) driver = new GraphicEq(sessionId);
                    else if (Build.VERSION.SDK_INT >= 28) driver = new StaticEq(sessionId, path);
                    else break;
                }
                return driver.apply(target);
            } catch (BusyException busy) {
                return stop("Звуковым эффектом управляет другое приложение");
            } catch (RuntimeException failure) {
                Log.w(TAG, "Unavailable EQ path: " + path, failure);
                release();
                path = path.next(sessionId);
            }
        }
        return stop(sessionId == 0 ? "Для этого выхода нужен сеанс плеера"
                : "Обработка аудиосеанса недоступна");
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
        final EqPath path;
        private BassCurve current;

        Driver(T effect, EqPath path) {
            this.effect = effect;
            this.path = path;
        }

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
    private static final class StaticEq extends Driver<DynamicsProcessing> {
        private final boolean post;

        StaticEq(int session, EqPath path) {
            super(new DynamicsProcessing(PRIORITY, session, configuration(path == EqPath.POST)), path);
            this.post = path == EqPath.POST;
        }

        private static DynamicsProcessing.Config configuration(boolean post) {
            DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, BassCurve.BANDS);
            for (int i = 0; i < BassCurve.BANDS; i++) {
                eq.setBand(i, new DynamicsProcessing.EqBand(true, BassCurve.edge(i), 0f));
            }
            // Only the EQ stage is present. The platform adapts the two identical
            // channel templates to the session's actual channel count.
            DynamicsProcessing.Config.Builder builder = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    !post, post ? 0 : BassCurve.BANDS, false, 0,
                    post, post ? BassCurve.BANDS : 0, false)
                    // The default 10 ms window cannot resolve the low bands at 48 kHz.
                    .setPreferredFrameDuration(32f)
                    .setInputGainAllChannelsTo(BassCurve.INPUT_DB);
            if (post) builder.setPostEqAllChannelsTo(eq);
            else builder.setPreEqAllChannelsTo(eq);
            return builder.build();
        }

        @Override void write(BassCurve to) {
            for (int i = 1; i < BassCurve.BANDS - 1; i++) {
                DynamicsProcessing.EqBand band = new DynamicsProcessing.EqBand(
                        true, BassCurve.edge(i), to.boost(i));
                if (post) effect.setPostEqBandAllChannelsTo(i, band);
                else effect.setPreEqBandAllChannelsTo(i, band);
            }
        }

        @Override Result verify(BassCurve target) {
            DynamicsProcessing.Config config = effect.getConfig();
            int channels = effect.getChannelCount();
            if (channels <= 0 || config.isPreEqInUse() == post || config.isMbcInUse()
                    || config.isPostEqInUse() != post || config.isLimiterInUse()) {
                throw new IllegalStateException("Static EQ configuration unavailable");
            }
            for (int ch = 0; ch < channels; ch++) {
                DynamicsProcessing.Eq eq = post ? config.getPostEqByChannelIndex(ch)
                        : config.getPreEqByChannelIndex(ch);
                if (!eq.isInUse() || !eq.isEnabled() || eq.getBandCount() != BassCurve.BANDS
                        || !near(config.getInputGainByChannelIndex(ch), BassCurve.INPUT_DB)) {
                    throw new IllegalStateException("Unconfirmed EQ channel");
                }
                for (int i = 0; i < BassCurve.BANDS; i++) {
                    DynamicsProcessing.EqBand actual = eq.getBand(i);
                    if (!actual.isEnabled() || !near(actual.getCutoffFrequency(), BassCurve.edge(i))
                            || !near(actual.getGain(), target.boost(i))) {
                        throw new IllegalStateException("Unconfirmed EQ band");
                    }
                }
            }
            return new Result(post ? "PostEQ" : "PreEQ", "Фиксированное усиление", target.gainDb);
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

        GraphicEq(int session) { super(new Equalizer(PRIORITY, session), EqPath.GRAPHIC); }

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
                if (actual < 0 || actual > maxMb || actual > BassCurve.MAX_GAIN_DB * 100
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
