package io.github.atfa.lazytype;

public final class VoiceGestureTest {
    private static void check(VoiceGesture.Direction got, VoiceGesture.Direction want) {
        if (got != want) throw new AssertionError(got + " != " + want);
    }
    private static void check(VoiceGesture.Outcome got, VoiceGesture.Outcome want) {
        if (got != want) throw new AssertionError(got + " != " + want);
    }
    public static void main(String[] args) {
        check(VoiceGesture.direction(0, 0, 56, 88), VoiceGesture.Direction.NONE);
        check(VoiceGesture.direction(80, 4, 56, 88), VoiceGesture.Direction.HORIZONTAL);
        check(VoiceGesture.direction(-80, 4, 56, 88), VoiceGesture.Direction.HORIZONTAL);
        check(VoiceGesture.direction(4, -80, 56, 88), VoiceGesture.Direction.NONE);
        check(VoiceGesture.direction(4, 80, 56, 88), VoiceGesture.Direction.NONE);
        check(VoiceGesture.direction(4, -90, 56, 88), VoiceGesture.Direction.UP);
        check(VoiceGesture.direction(4, 90, 56, 88), VoiceGesture.Direction.DOWN);
        check(VoiceGesture.direction(56, 50, 56, 88), VoiceGesture.Direction.NONE);
        check(VoiceGesture.direction(90, 90, 56, 88), VoiceGesture.Direction.NONE);
        check(VoiceGesture.direction(90, -50, 56, 88), VoiceGesture.Direction.HORIZONTAL);

        check(VoiceGesture.outcome(VoiceGesture.Direction.HORIZONTAL, true, true, false, false), VoiceGesture.Outcome.BORROW);
        check(VoiceGesture.outcome(VoiceGesture.Direction.HORIZONTAL, false, false, true, false), VoiceGesture.Outcome.BORROW);
        check(VoiceGesture.outcome(VoiceGesture.Direction.UP, true, true, false, false), VoiceGesture.Outcome.CANCEL);
        check(VoiceGesture.outcome(VoiceGesture.Direction.DOWN, true, true, false, false), VoiceGesture.Outcome.CANCEL);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, true, false, false), VoiceGesture.Outcome.FINISH);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, false, false, false), VoiceGesture.Outcome.CLICK);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, false, false, true, false), VoiceGesture.Outcome.CLICK);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, false, false, false, false), VoiceGesture.Outcome.NONE);
        // Press-to-record: a quick release is a tap even if a syllable slipped into the discarded audio.
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, true, true, false), VoiceGesture.Outcome.CLICK);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, false, true, false), VoiceGesture.Outcome.CLICK);
        check(VoiceGesture.outcome(VoiceGesture.Direction.HORIZONTAL, true, true, true, false), VoiceGesture.Outcome.BORROW);

        // Tap-to-talk: the same quick tap latches the running capture instead of typing one space.
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, false, true, true), VoiceGesture.Outcome.LATCH);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, true, true, true), VoiceGesture.Outcome.LATCH);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, false, false, true), VoiceGesture.Outcome.CLICK);
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, true, true, false, true), VoiceGesture.Outcome.FINISH);
        // Nothing captured (no permission, no model): the tap still types a space rather than latching nothing.
        check(VoiceGesture.outcome(VoiceGesture.Direction.NONE, false, false, true, true), VoiceGesture.Outcome.CLICK);
        // Swiping stays the borrow gesture in both modes, and up/down still cancels on the first press.
        check(VoiceGesture.outcome(VoiceGesture.Direction.HORIZONTAL, true, true, true, true), VoiceGesture.Outcome.BORROW);
        check(VoiceGesture.outcome(VoiceGesture.Direction.UP, true, true, true, true), VoiceGesture.Outcome.CANCEL);

        check(VoiceGesture.stopOutcome(VoiceGesture.Direction.NONE, true), VoiceGesture.Outcome.FINISH);
        check(VoiceGesture.stopOutcome(VoiceGesture.Direction.NONE, false), VoiceGesture.Outcome.NONE);
        check(VoiceGesture.stopOutcome(VoiceGesture.Direction.UP, true), VoiceGesture.Outcome.CANCEL);
        check(VoiceGesture.stopOutcome(VoiceGesture.Direction.DOWN, true), VoiceGesture.Outcome.CANCEL);
        check(VoiceGesture.stopOutcome(VoiceGesture.Direction.HORIZONTAL, true), VoiceGesture.Outcome.BORROW);
        check(VoiceGesture.stopOutcome(VoiceGesture.Direction.HORIZONTAL, false), VoiceGesture.Outcome.BORROW);
        System.out.println("VoiceGesture tests passed");
    }
}
