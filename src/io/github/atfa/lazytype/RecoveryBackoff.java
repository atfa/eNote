package io.github.atfa.lazytype;

/** Finite local recovery budget, reset only after a stable connection or a new authorization/bind. */
final class RecoveryBackoff {
    static final long STABLE_MS = 60_000L;
    static final long EXHAUSTED = -1L;
    private static final int LIMIT = 4;
    private int retries;

    long afterFailure(long healthyForMs) {
        if (healthyForMs >= STABLE_MS) reset();
        if (retries >= LIMIT) return EXHAUSTED;
        return 1_000L << retries++;
    }

    int attempts() { return retries; }

    void reset() { retries = 0; }
}
