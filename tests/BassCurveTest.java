package io.github.subtonetv.audio;

import java.util.Arrays;

/** Regression checks for intended gains. The Android driver is tested separately. */
public final class BassCurveTest {
    public static void main(String[] args) {
        for (int step = 0; step <= 90; step++) {
            BassCurve curve = new BassCurve(step / 10f);
            verifyDynamics(curve);
            verifyGraphicEq(curve);
        }
        verifyRamps();
        verifyEqualizerLimits();
        verifyInvalidParameters();
        System.out.println("BassCurveTest passed (91 gain values, dynamics, unity, transitions and EQ limits)");
    }

    private static void verifyDynamics(BassCurve curve) {
        check(BassCurve.INPUT_DB == 0f, "a bass change must not lower input gain");
        check(BassCurve.edge(0) < 20 && curve.boost(0) == 0, "subsonic boost");
        check(BassCurve.edge(1) >= 60 && curve.boost(1) == curve.gainDb, "bass boost");
        int last = BassCurve.BANDS - 1;
        check(BassCurve.edge(last - 1) <= 150 && BassCurve.edge(last) >= 20000, "voice band boundary");
        check(curve.boost(last) == 0f && curve.ratio(last) == 1f, "voice/treble level");
        for (int band = 0; band < BassCurve.BANDS; band++) {
            if (band > 0) check(BassCurve.edge(band) > BassCurve.edge(band-1), "band order");
            if (band > 1) check(curve.boost(band) <= curve.boost(band-1), "uneven roll-off");
            check(curve.boost(band) >= 0f, "negative make-up gain");
            check(curve.ratio(band) >= 1f && curve.ratio(band) <= 4f, "compressor ratio");
            if (curve.boost(band) == 0f) check(curve.ratio(band) == 1f, "non-bass compression");
            double previous = Double.POSITIVE_INFINITY;
            for (int input = -60; input <= -3; input++) {
                double boost = expectedBoost(curve, band, input);
                check(boost >= -0.0001 && boost <= previous + .0001, "gain must ease toward unity");
                previous = boost;
                if (input <= -20) check(Math.abs(boost - curve.boost(band)) < .0001, "quiet detail");
                if (band == last || band == 0) check(boost == 0d, "unrelated frequencies changed");
            }
            check(Math.abs(previous) < .0001, "full-scale sine should not receive added gain");
        }
    }

    // Steady-state soft-knee model. Excludes vendor-specific smoothing and the final limiter.
    private static double expectedBoost(BassCurve curve, int band, double inputDb) {
        double x = inputDb - BassCurve.THRESHOLD_DB;
        double width = BassCurve.KNEE_DB;
        double over = x < -width/2 ? 0 : x > width/2 ? x : Math.pow(x + width/2, 2) / (2*width);
        return curve.boost(band) - over * (1 - 1d / curve.ratio(band));
    }

    private static void verifyGraphicEq(BassCurve curve) {
        int[] bands = {10, 31, 63, 90, 125, 150, 230, 500, 1000, 4000, 8000, 16000};
        short[] levels = curve.equalizerLevels(bands, 1500);
        int peak = Math.min(300, Math.round(curve.gainDb * 100));
        check(levels[0] == 0 && levels[1] == peak && levels[2] == peak, "bass amplitude");
        for (int i = 3; i < levels.length; i++) {
            check(levels[i] <= levels[i - 1] && levels[i] >= 0, "EQ must never attenuate");
            if (bands[i] >= 150) check(levels[i] == 0, "voice/treble changed by EQ");
        }
    }

    private static void verifyRamps() {
        BassCurve from = new BassCurve(0);
        BassCurve to = new BassCurve(9);
        for (int step = 1; step <= 5; step++) {
            BassCurve up = from.towards(to, step, 5);
            BassCurve down = to.towards(from, step, 5);
            verifyDynamics(up);
            verifyDynamics(down);
            check(Math.abs(up.gainDb + down.gainDb - 9) < 0.001f, "asymmetric gain ramp");
        }
        check(from.towards(to, 5, 5) == to, "target not reached");
    }

    private static void verifyEqualizerLimits() {
        int[] coarse = {60, 230, 910, 3600, 14000};
        BassCurve curve = new BassCurve(9);
        check(Arrays.equals(curve.equalizerLevels(coarse, 180),
                new short[]{180, 0, 0, 0, 0}), "limited adjustment range");
        check(Arrays.equals(curve.equalizerLevels(coarse, 1500),
                new short[]{300, 0, 0, 0, 0}), "graphic EQ ceiling");
        check(Arrays.equals(new BassCurve(0).equalizerLevels(coarse, 1500),
                new short[5]), "zero gain");
    }

    private static void verifyInvalidParameters() {
        reject(() -> new BassCurve(-1));
        reject(() -> new BassCurve(10));
        reject(() -> new BassCurve(Float.NaN));
        BassCurve curve = new BassCurve(3);
        reject(() -> curve.equalizerLevels(new int[]{}, 1500));
        reject(() -> curve.equalizerLevels(new int[]{200, 1000}, 1500));
        reject(() -> curve.equalizerLevels(new int[]{60, 80}, 1500));
        reject(() -> curve.equalizerLevels(new int[]{60, 60, 1000}, 1500));
        reject(() -> curve.equalizerLevels(new int[]{60, 1000}, 0));
        reject(() -> curve.equalizerLevels(new int[]{60, 1000}, -500));
    }

    private static void reject(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Invalid input accepted");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
