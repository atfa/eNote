package io.github.atfa.lazytype;

/**
 * Main-thread generation gate: final results are consumed at most once.
 * A released take can still be transcribing while the next one records, so it keeps its one result
 * in a separate slot instead of being invalidated by the newer token.
 */
final class VoiceSession {
    private long generation;
    private boolean valid, released;
    private long settling = -1;
    long start() {
        if (valid && released) settling = generation;
        valid = true; released = false;
        return ++generation;
    }
    void cancel() { valid = false; released = false; settling = -1; generation++; }
    void release(long token) { if (valid && generation == token) released = true; }
    /** True while a released take is only waiting for its transcript. */
    boolean settling(long token) { return valid && released && generation == token; }
    boolean partial(long token) { return valid && !released && generation == token; }
    boolean finish(long token) {
        if (token == settling) { settling = -1; return true; }
        if (!valid || !released || generation != token) return false;
        valid = false;
        return true;
    }
}
