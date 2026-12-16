package io.github.subtonetv.audio;

import java.util.Arrays;

/** Host JVM tests. These validate requested settings, not the TV's acoustic output. */
public final class BassCurveTest {
    public static void main(String[] args) {
        for (int gain = 0; gain <= 9; gain++) {
            for (int cutoff = 40; cutoff <= 160; cutoff++) {
                BassCurve curve = new BassCurve(gain, cutoff);
                verifyDynamics(curve);
                verifyGraphicEq(curve);
            }
        }
        verifyRamps();
        verifyEqualizerLimits();
        verifyInvalidParameters();
        System.out.println("BassCurveTest passed (1210 settings, transitions and error cases)");
    }

    private static void verifyDynamics(BassCurve curve) {
        check(curve.edge(0) < 20 && curve.boost(0) == 0, "subsonic boost");
        check(curve.edge(1) == curve.cutoffHz, "wrong bass edge");
        check(curve.boost(1) == curve.gainDb, "wrong relative gain");
        check(curve.boost(4) == 0 && curve.edge(4) >= 20000, "treble changed");
        check(curve.inputDb <= -curve.gainDb * 0.5f, "insufficient input attenuation");
        float bassDb = curve.boost(1) + curve.inputDb;
        check(bassDb <= 3 && (curve.gainDb == 0 ? bassDb == 0 : bassDb > 0), "net bass gain");
        for (int band = 1; band < BassCurve.BANDS; band++) {
            check(curve.edge(band) > curve.edge(band - 1), "overlapping bands");
            check(curve.boost(band) >= 0, "negative EQ gain");
            if (band > 1) check(curve.boost(band) <= curve.boost(band - 1), "uneven roll-off");
        }
    }

    private static void verifyGraphicEq(BassCurve curve) {
        int[] bands = {10, 31, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
        short[] levels = curve.equalizerLevels(bands, -1500);
        int cut = -Math.min(600, Math.round(curve.gainDb * 100));
        check(levels[0] == cut && levels[1] == 0, "subsonic or bass gain");
        for (int i = 2; i < levels.length; i++) {
            check(levels[i] <= levels[i - 1] && levels[i] >= cut, "EQ slope");
            if (bands[i] >= 2 * curve.cutoffHz) check(levels[i] == cut, "unbalanced treble");
        }
    }

    private static void verifyRamps() {
        BassCurve from = new BassCurve(0, 40);
        BassCurve to = new BassCurve(9, 160);
        for (int step = 1; step <= 5; step++) {
            BassCurve up = from.towards(to, step, 5);
            BassCurve down = to.towards(from, step, 5);
            verifyDynamics(up);
            verifyDynamics(down);
            check(Math.abs(up.gainDb + down.gainDb - 9) < 0.001f, "asymmetric gain ramp");
            check(up.cutoffHz + down.cutoffHz == 200, "asymmetric frequency ramp");
        }
        check(from.towards(to, 5, 5) == to, "target not reached");
    }

    private static void verifyEqualizerLimits() {
        int[] coarse = {60, 230, 910, 3600, 14000};
        BassCurve curve = new BassCurve(9, 40);
        check(Arrays.equals(curve.equalizerLevels(coarse, -300),
                new short[]{0, -300, -300, -300, -300}), "limited adjustment range");
        check(Arrays.equals(curve.equalizerLevels(coarse, -1500),
                new short[]{0, -600, -600, -600, -600}), "graphic EQ ceiling");
        check(Arrays.equals(new BassCurve(0, 100).equalizerLevels(coarse, -1500),
                new short[5]), "zero gain");
    }

    private static void verifyInvalidParameters() {
        reject(() -> new BassCurve(-1, 80));
        reject(() -> new BassCurve(10, 80));
        reject(() -> new BassCurve(Float.NaN, 80));
        reject(() -> new BassCurve(3, 39));
        reject(() -> new BassCurve(3, 161));
        BassCurve curve = new BassCurve(3, 80);
        reject(() -> curve.equalizerLevels(new int[]{}, -1500));
        reject(() -> curve.equalizerLevels(new int[]{200, 1000}, -1500));
        reject(() -> curve.equalizerLevels(new int[]{60, 80}, -1500));
        reject(() -> curve.equalizerLevels(new int[]{60, 60, 1000}, -1500));
        reject(() -> curve.equalizerLevels(new int[]{60, 1000}, 0));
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
