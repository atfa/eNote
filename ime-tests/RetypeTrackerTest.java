package io.github.atfa.lazytype;

/** Telling "fix this letter" apart from "clear the whole thing". */
public final class RetypeTrackerTest {
    public static void main(String[] args) {
        // Deleting a letter and typing a different one in that slot is a correction.
        RetypeTracker tracker = new RetypeTracker();
        tracker.onDelete(3, 'n');
        if (tracker.onType(3, 'l') != 'n')
            throw new AssertionError("retyping a swapped letter must report the old one");

        // Typing the same letter back says nothing: neither letter was wrong.
        tracker.onDelete(3, 'n');
        if (tracker.onType(3, 'n') != 0)
            throw new AssertionError("retyping the same letter is not a correction");

        // Fresh typing, with nothing deleted in that slot, is never a correction.
        tracker.reset();
        if (tracker.onType(2, 'x') != 0)
            throw new AssertionError("fresh typing must not be reported as a replacement");

        // A slot deleted at one index is not corrected by typing at another.
        tracker.reset();
        tracker.onDelete(4, 'n');
        if (tracker.onType(3, 'l') != 0)
            throw new AssertionError("only the same slot counts as a replacement");

        // Emptying the input is a wipe: an abandoned word, not a corrected letter.
        tracker.reset();
        tracker.onDelete(2, 'n');
        tracker.onDelete(1, 'i');
        tracker.onWipe();
        if (tracker.onType(1, 'l') != 0 || !tracker.isEmpty())
            throw new AssertionError("a wipe must forget everything that was deleted");

        // A run inside the limit is still tracked; one deletion past it is a rewrite, so the
        // whole run is forgotten — the user is deleting more than a single wrong letter.
        tracker.reset();
        for (int index = RetypeTracker.MAX_RUN - 1; index >= 0; index--) {
            tracker.onDelete(index, 'a');
        }
        if (tracker.isEmpty())
            throw new AssertionError("a run inside the limit must still be tracked");
        tracker.onDelete(RetypeTracker.MAX_RUN, 'a');
        if (!tracker.isEmpty())
            throw new AssertionError("a run past the limit must be treated as a wipe: "
                    + tracker.pending());

        // The run counter resets as soon as a letter is typed, so two separate fixes both count.
        tracker.reset();
        tracker.onDelete(3, 'n');
        if (tracker.onType(3, 'l') != 'n' || tracker.runLength() != 0)
            throw new AssertionError("typing must end the deletion run");
        tracker.onDelete(4, 'f');
        if (tracker.onType(4, 'h') != 'f')
            throw new AssertionError("a second, separate fix must still be attributed");

        // reset() drops everything (a partial commit moves every index).
        tracker.reset();
        tracker.onDelete(2, 'n');
        tracker.reset();
        if (tracker.onType(2, 'l') != 0 || !tracker.isEmpty())
            throw new AssertionError("reset must drop stale slots");

        System.out.println("RetypeTracker tests passed");
    }
}