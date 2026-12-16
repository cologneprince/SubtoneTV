package io.github.subtonetv;

/** Verify the generated samples on the host JVM before they reach the Android mixer. */
public final class BassCheckTest {
    public static void main(String[] args) {
        short[] pcm = BassCheck.Signal.render();
        int rate = BassCheck.Signal.RATE;
        check(rate == 48000 && pcm.length == 2 * 5 * rate, "duration");
        int peak = 0;
        for (int frame = 0; frame < pcm.length / 2; frame++) {
            int sample = pcm[frame * 2];
            check(sample == pcm[frame * 2 + 1], "stereo phase");
            peak = Math.max(peak, Math.abs(sample));
            int offset = frame - rate / 2;
            if (offset < 0 || offset % (3 * rate / 2) >= 6 * rate / 5) {
                check(sample == 0, "missing silence");
            }
            if (frame > 0) check(Math.abs(sample - pcm[frame * 2 - 2]) < 20, "abrupt step");
        }
        double peakDb = 20 * Math.log10(peak / 32768.0);
        check(peakDb <= -24 && peakDb >= -30, "peak level");
        checkPulse(pcm, rate, 500, 50);
        checkPulse(pcm, rate, 2000, 70);
        checkPulse(pcm, rate, 3500, 90);
        System.out.println("BassCheckTest passed (5 s, stereo, 50/70/90 Hz, peak "
                + Math.round(peakDb * 10) / 10.0 + " dBFS)");
    }

    private static void checkPulse(short[] pcm, int rate, int startMs, int hz) {
        int first = startMs * rate / 1000;
        int frames = rate * 6 / 5;
        check(BassCheck.Signal.frequencyAt(first) == hz, "UI label");
        double signal = 0;
        double error = 0;
        for (int i = 0; i < frames; i++) {
            int sample = pcm[2 * (first + i)];
            if (i < rate / 100 || i >= frames - rate / 100) {
                check(Math.abs(sample) < 20, "missing fade");
            }
            if (i >= rate / 5 && i < rate) {
                double ideal = 1400 * Math.sin(2 * Math.PI * hz * i / rate);
                signal += ideal * ideal;
                error += (sample - ideal) * (sample - ideal);
            }
        }
        check(error / signal < 1.0e-7, "unexpected waveform at " + hz + " Hz");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
