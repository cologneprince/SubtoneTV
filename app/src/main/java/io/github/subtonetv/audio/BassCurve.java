package io.github.subtonetv.audio;

/** Audio policy independent of the device's audio-effect implementation. */
final class BassCurve {
    static final int MAX_GAIN_DB = 9;
    static final int MIN_HZ = 40;
    static final int MAX_HZ = 160;
    static final int BANDS = 5;

    final float gainDb;
    final int cutoffHz;
    final float inputDb;

    BassCurve(float gainDb, int cutoffHz) {
        if (!(gainDb >= 0 && gainDb <= MAX_GAIN_DB) || cutoffHz < MIN_HZ || cutoffHz > MAX_HZ) {
            throw new IllegalArgumentException("Invalid bass curve");
        }
        this.gainDb = gainDb;
        this.cutoffHz = cutoffHz;
        // Limit the net low-frequency increase before the linked limiter to +3 dB.
        inputDb = -Math.max(gainDb * 0.5f, gainDb - 3f);
    }

    // DynamicsProcessing uses upper band edges in Hz, not centre frequencies.
    int edge(int band) {
        switch (band) {
            case 0: return 15;
            case 1: return cutoffHz;
            case 2: return Math.round(1.35f * cutoffHz);
            case 3: return Math.round(1.75f * cutoffHz);
            case 4: return 20000;
            default: throw new IllegalArgumentException("Invalid band");
        }
    }

    float boost(int band) {
        switch (band) {
            case 0: return 0f;
            case 1: return gainDb;
            case 2: return gainDb * 0.50f;
            case 3: return gainDb * 0.15f;
            case 4: return 0f;
            default: throw new IllegalArgumentException("Invalid band");
        }
    }

    BassCurve towards(BassCurve target, int step, int count) {
        if (step == count) return target;
        float mix = step / (float) count;
        return new BassCurve(gainDb + (target.gainDb - gainDb) * mix,
                Math.round(cutoffHz + (target.cutoffHz - cutoffHz) * mix));
    }

    // A graphic EQ has no linked limiter. Keep every band at or below unity.
    // The hardware may only expose a single bass band, e.g. 60 Hz.
    short[] equalizerLevels(int[] centersHz, int minMb) {
        if (minMb >= 0 || centersHz.length < 2 || centersHz[centersHz.length - 1] < 400) {
            throw new IllegalArgumentException("Insufficient equalizer range");
        }
        int firstBass = 0;
        int previous = 0;
        for (int hz : centersHz) {
            if (hz <= previous) throw new IllegalArgumentException("Invalid band order");
            if (hz >= 20 && firstBass == 0) firstBass = hz;
            previous = hz;
        }
        if (firstBass == 0 || firstBass > MAX_HZ) {
            throw new IllegalArgumentException("No bass band");
        }
        int knee = Math.max(cutoffHz, firstBass);
        int depthMb = Math.min(Math.round(gainDb * 100), Math.min(600, -minMb));
        short[] levels = new short[centersHz.length];
        for (int i = 0; i < centersHz.length; i++) {
            float x = centersHz[i] / (float) knee - 1f;
            x = centersHz[i] < 20 ? 1f : Math.max(0f, Math.min(1f, x));
            float slope = x * x * (3f - 2f * x);
            levels[i] = (short) -Math.round(slope * depthMb);
        }
        return levels;
    }
}
