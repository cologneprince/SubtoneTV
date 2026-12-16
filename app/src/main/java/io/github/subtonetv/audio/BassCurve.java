package io.github.subtonetv.audio;

/** Level-dependent bass boost. All gain values are in dB unless marked as millibels. */
final class BassCurve {
    static final int MAX_GAIN_DB = 9;
    static final float THRESHOLD_DB = -16f;
    static final float KNEE_DB = 4f;
    static final float INPUT_DB = 0f;
    static final int EQ_LIMIT_MB = 300;

    // Fixed upper edges for the Android multiband processor. Leave DC, subsonic
    // energy and everything above the transition region at unity.
    private static final int[] EDGES_HZ = {16, 80, 110, 145, 20000};
    private static final float[] WEIGHTS = {0f, 1f, 0.48f, 0.12f, 0f};
    static final int BANDS = EDGES_HZ.length;
    final float gainDb;

    BassCurve(float gainDb) {
        if (!(gainDb >= 0 && gainDb <= MAX_GAIN_DB)) {
            throw new IllegalArgumentException("Invalid bass gain");
        }
        this.gainDb = gainDb;
    }

    static int edge(int band) { return EDGES_HZ[band]; }

    float boost(int band) { return gainDb * WEIGHTS[band]; }

    float ratio(int band) {
        // At -3 dBFS RMS (roughly a full-scale sine), compression cancels
        // the added boost. Unboosted bands are always 1:1, including during ramps.
        float span = -3f - THRESHOLD_DB;
        return span / (span - boost(band));
    }

    BassCurve towards(BassCurve target, int step, int count) {
        if (step == count) return target;
        return new BassCurve(gainDb + (target.gainDb - gainDb) * step / count);
    }

    // Some devices provide only a graphic EQ, without a limiter. Never emulate
    // boost by lowering other bands. Restrict its gain to +3 dB or the driver limit.
    short[] equalizerLevels(int[] centersHz, int maxMb) {
        if (maxMb <= 0 || centersHz.length < 2 || centersHz[centersHz.length - 1] < 400) {
            throw new IllegalArgumentException("Insufficient equalizer range");
        }
        int peak = Math.min(Math.round(gainDb * 100), Math.min(EQ_LIMIT_MB, maxMb));
        short[] levels = new short[centersHz.length];
        int previous = 0;
        boolean bass = false;
        for (int i = 0; i < centersHz.length; i++) {
            int hz = centersHz[i];
            if (hz <= previous) throw new IllegalArgumentException("Invalid band order");
            previous = hz;
            if (hz < 20 || hz >= 150) continue;
            bass = true;
            float x = Math.max(0f, (hz - 80) / 70f);
            levels[i] = (short) Math.round(peak * (1f - x * x * (3f - 2f * x)));
        }
        if (!bass) throw new IllegalArgumentException("No bass band");
        return levels;
    }
}
