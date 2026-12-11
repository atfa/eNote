package io.github.atfa.lazytype;

/** A short press is one tap; after the first repeat the release never adds a tap. */
final class QuickRepeat {
    static final long INITIAL_MS = 420, INTERVAL_MS = 85;
    private boolean down, repeated;

    void start() { down = true; repeated = false; }
    boolean tick() {
        if (!down) return false;
        repeated = true;
        return true;
    }
    boolean release() {
        boolean tap = down && !repeated;
        cancel();
        return tap;
    }
    void cancel() { down = false; repeated = false; }
}
