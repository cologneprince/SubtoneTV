package io.github.subtonetv.audio;

import java.util.Arrays;

/** Regression checks for intended gains. The Android driver is tested separately. */
public final class BassCurveTest {
    public static void main(String[] args) {
        check(BassCurve.MAX_GAIN_DB == 9, "gain range");
        check(BassCurve.INPUT_DB == 0f, "input gain must remain at unity");
        for (int step = 0; step <= 90; step++) {
            float requested = step / 10f;
            BassCurve curve = new BassCurve(requested);
            verifyStaticGain(curve, requested);
            verifyGraphicEq(curve, 180);
            verifyGraphicEq(curve, 650);
            verifyGraphicEq(curve, 1500);
        }
        verifyRamps();
        verifyEqualizerLimits();
        verifyInvalidParameters();
        System.out.println("BassCurveTest passed (91 static gains, unity, transitions and hardware ranges)");
    }

    private static void verifyStaticGain(BassCurve curve, float requested) {
        check(Math.abs(curve.gainDb - requested) < .0001f, "incorrect gain");
        check(BassCurve.edge(0) < 20 && curve.boost(0) == 0, "subsonic boost");
        check(BassCurve.edge(1) >= 60 && Math.abs(curve.boost(1) - requested) < .0001f, "bass boost");
        check(Math.abs(curve.boost(2) - requested * .48f) < .0001f, "upper bass");
        check(Math.abs(curve.boost(3) - requested * .12f) < .0001f, "transition band");
        int last = BassCurve.BANDS - 1;
        check(BassCurve.edge(last - 1) <= 150 && BassCurve.edge(last) >= 20000, "voice band boundary");
        check(curve.boost(last) == 0f, "voice/treble level");
        for (int band = 1; band < BassCurve.BANDS; band++) {
            check(BassCurve.edge(band) > BassCurve.edge(band-1), "band order");
            if (band > 1) check(curve.boost(band) <= curve.boost(band-1), "uneven roll-off");
            check(curve.boost(band) >= 0f, "negative EQ gain");
        }
    }

    private static void verifyGraphicEq(BassCurve curve, int maxMb) {
        int[] bands = {10, 20, 31, 63, 80, 90, 125, 150, 230, 500, 1000, 4000, 8000, 16000};
        short[] levels = curve.equalizerLevels(bands, maxMb);
        int peak = Math.min(maxMb, Math.round(curve.gainDb * 100));
        check(levels.length == bands.length && levels[0] == 0, "graphic EQ subsonic level");
        for (int i = 1; i <= 4; i++) check(levels[i] == peak, "bass amplitude");
        for (int i = 5; i < levels.length; i++) {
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
            float delta = 9f * step / 5;
            verifyStaticGain(up, delta);
            verifyStaticGain(down, 9f - delta);
        }
        check(from.towards(to, 5, 5) == to, "target not reached");
    }

    private static void verifyEqualizerLimits() {
        int[] coarse = {60, 230, 910, 3600, 14000};
        BassCurve curve = new BassCurve(9);
        check(Arrays.equals(curve.equalizerLevels(coarse, 180),
                new short[]{180, 0, 0, 0, 0}), "limited adjustment range");
        check(Arrays.equals(curve.equalizerLevels(coarse, 1500),
                new short[]{900, 0, 0, 0, 0}), "full requested gain on capable hardware");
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
