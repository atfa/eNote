package io.github.atfa.lazytype;

public final class QuickRepeatTest {
    public static void main(String[] args) {
        QuickRepeat key = new QuickRepeat();
        check(!key.release());
        key.start();
        check(key.release()); // A tap emits exactly once, on release.
        check(!key.tick());
        key.start();
        check(key.tick() && key.tick() && key.tick());
        check(!key.release()); // No extra write after the last repeat.
        check(!key.tick());
        key.start();
        key.cancel(); // Editor lost, button left, or window detached.
        check(!key.release() && !key.tick());
        key.start();
        check(key.release());
        System.out.println("QuickRepeat tests passed");
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError("Unexpected repeat transition");
    }
}
