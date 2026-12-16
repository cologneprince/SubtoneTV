package io.github.subtonetv.audio;

/** Ordered alternatives for one session. A mix may never use the system graphic EQ. */
enum EqPath {
    PRE, POST, GRAPHIC, NONE;

    static EqPath first(int sdk, int session) {
        if (session < 0) return NONE;
        if (sdk >= 28) return PRE;
        return session == 0 ? NONE : GRAPHIC;
    }

    EqPath next(int session) {
        if (this == PRE) return POST;
        if (this == POST && session > 0) return GRAPHIC;
        return NONE;
    }
}
