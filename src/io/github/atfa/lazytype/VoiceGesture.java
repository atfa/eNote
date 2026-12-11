package io.github.atfa.lazytype;

final class VoiceGesture {
    enum Direction { NONE, HORIZONTAL, UP, DOWN }
    enum Outcome { FINISH, CANCEL, BORROW, CLICK, LATCH, NONE }

    /** Vertical cancellation needs a clearly larger travel than the horizontal borrow so a slight finger drift is ignored. */
    static Direction direction(float x, float y, float horizontal, float vertical) {
        float ax = Math.abs(x), ay = Math.abs(y);
        if (ax >= horizontal && ax > ay * 1.5f) return Direction.HORIZONTAL;
        if (ay >= vertical && ay > ax) return y < 0 ? Direction.UP : Direction.DOWN;
        return Direction.NONE;
    }

    /**
     * Release decision for the press that owns the microphone. Recording starts on press, so a quick release is a
     * tap: its few milliseconds of audio are thrown away and the tap is handled as one space. With tap-to-talk on,
     * the same tap instead latches the running capture, which then waits for a second tap. A horizontal swipe always
     * borrows the text keyboard, vertical travel cancels, and only a held press that actually captured sound is
     * transcribed on release.
     */
    static Outcome outcome(Direction dir, boolean started, boolean heard, boolean tap, boolean tapToTalk) {
        if (dir == Direction.HORIZONTAL) return Outcome.BORROW;
        if (dir == Direction.UP || dir == Direction.DOWN) return Outcome.CANCEL;
        if (tapToTalk && tap && started) return Outcome.LATCH;
        if (tap) return Outcome.CLICK;
        if (started && heard) return Outcome.FINISH;
        if (started) return Outcome.CLICK;
        return Outcome.NONE;
    }

    /**
     * Release decision for the second press of a latched session. The capture already runs, so a plain release
     * writes it; up or down still discards everything, and horizontal still borrows the text keyboard.
     */
    static Outcome stopOutcome(Direction dir, boolean started) {
        if (dir == Direction.HORIZONTAL) return Outcome.BORROW;
        if (dir == Direction.UP || dir == Direction.DOWN) return Outcome.CANCEL;
        return started ? Outcome.FINISH : Outcome.NONE;
    }
}
