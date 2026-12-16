package io.github.subtonetv.audio;

/** Static bass EQ. All gain values are in dB unless marked as millibels. */
final class BassCurve {
    static final int MAX_GAIN_DB = 9;
    static final float INPUT_DB = 0f;

    // Fixed upper edges for the Android equalizer. Leave DC, subsonic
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

    // Smooth only explicit changes from the remote, independently of signal level.
    BassCurve towards(BassCurve target, int step, int count) {
        if (step == count) return target;
        return new BassCurve(gainDb + (target.gainDb - gainDb) * step / count);
    }

    // Respect the driver's writable range without lowering unrelated bands.
    short[] equalizerLevels(int[] centersHz, int maxMb) {
        if (maxMb <= 0 || centersHz.length < 2 || centersHz[centersHz.length - 1] < 400) {
            throw new IllegalArgumentException("Insufficient equalizer range");
        }
        int peak = Math.min(Math.round(gainDb * 100), maxMb);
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
