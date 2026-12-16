package io.github.subtonetv.audio;

import static io.github.subtonetv.audio.EqPath.*;

/** Exercise every rejection, including errors after an effect was connected. */
public final class EqPathTest {
    public static void main(String[] args) {
        for (int api = 26; api <= 36; api++) {
            expect(api, -1);
            if (api < 28) {
                expect(api, 0);
                expect(api, 1, GRAPHIC);
            } else {
                expect(api, 0, PRE, POST);
                expect(api, 929, PRE, POST, GRAPHIC);
            }
        }
        System.out.println("EqPathTest passed (API 26-36, no graphic EQ on the mix)");
    }

    private static void expect(int api, int session, EqPath... paths) {
        EqPath candidate = EqPath.first(api, session);
        for (EqPath path : paths) {
            if (candidate != path) throw new AssertionError("Unexpected path " + candidate);
            candidate = candidate.next(session);
        }
        if (candidate != NONE) throw new AssertionError("Unexpected fallback " + candidate);
    }
}
