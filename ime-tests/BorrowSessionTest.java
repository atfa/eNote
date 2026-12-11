package io.github.atfa.lazytype;

import static io.github.atfa.lazytype.BorrowSession.NONE;
import static io.github.atfa.lazytype.BorrowSession.Phase.*;

public final class BorrowSessionTest {
    private static final String OWN = "lazy", TARGET = "text";
    private static final int OLD = 1, TEXT = 2;

    public static void main(String[] args) {
        BorrowSession s = visible();
        step(s, 3_000, TARGET, TEXT, NONE, VISIBLE); // Continued typing/"send" without hiding.
        step(s, 4_000, TARGET, TEXT, OLD, VISIBLE); // Unrelated removal while keyboard remains visible.
        step(s, 4_100, TARGET, NONE, TEXT, CONFIRMING_HIDDEN);
        step(s, 4_749, TARGET, NONE, NONE, CONFIRMING_HIDDEN);
        step(s, 4_750, TARGET, NONE, NONE, RETURN);

        s = start();
        step(s, 100, OWN, OLD, NONE, WAITING);
        step(s, 200, TARGET, OLD, NONE, WAITING); // Old IME still around after selection changed.
        step(s, 300, TARGET, NONE, OLD, WAITING);
        step(s, BorrowSession.APPEAR_TIMEOUT, TARGET, NONE, NONE, STOPPED);
        reason(s, "appearance-timeout");

        s = start();
        step(s, 150, TARGET, TEXT, NONE, CONFIRMING_VISIBLE);
        step(s, 200, TARGET, NONE, TEXT, STOPPED); // Transition flicker.
        reason(s, "unstable-appearance");

        s = visible();
        step(s, 1_000, TARGET, NONE, TEXT, CONFIRMING_HIDDEN);
        step(s, 1_100, TARGET, TEXT, NONE, STOPPED);
        reason(s, "ime-window-reappeared");
        step(s, 2_000, TARGET, NONE, TEXT, STOPPED);

        s = visible();
        step(s, 1_000, TARGET, 3, TEXT, STOPPED);
        reason(s, "ime-window-replaced");
        s = visible();
        step(s, 1_000, TARGET, NONE, TEXT, CONFIRMING_HIDDEN);
        step(s, 1_650, "other", NONE, NONE, STOPPED);
        reason(s, "selection-changed");
        s = visible();
        step(s, 1_000, OWN, NONE, NONE, STOPPED);
        reason(s, "selection-changed");
        s = visible();
        step(s, 1_000, null, NONE, NONE, STOPPED);
        reason(s, "selection-changed");

        s = visible();
        step(s, 5_000, TARGET, TEXT, TEXT, VISIBLE); // Removal event can precede the updated snapshot.
        if (s.nextCheck() != 5_300) throw new AssertionError("stale removal snapshot not rechecked");
        step(s, 5_300, TARGET, NONE, NONE, CONFIRMING_HIDDEN); // Snapshot caught up; no new event needed.
        if (s.nextCheck() != 5_950) throw new AssertionError("hidden confirmation not scheduled");
        step(s, 5_949, TARGET, NONE, NONE, CONFIRMING_HIDDEN);
        step(s, 5_950, TARGET, NONE, NONE, RETURN);

        s = visible();
        step(s, 1_000, TARGET, TEXT, TEXT, VISIBLE);
        step(s, 1_300, TARGET, TEXT, NONE, VISIBLE); // Still visible on retry: don't keep polling.
        if (s.nextCheck() != BorrowSession.MAX_AGE) throw new AssertionError("recheck not cleared");

        s = visible();
        step(s, 1_000, TARGET, NONE, NONE, CONFIRMING_HIDDEN); // No removal event at all.
        step(s, 1_650, TARGET, NONE, NONE, RETURN);

        s = visible();
        observe(s, 1_000, TARGET, TEXT, false, NONE, NONE, CONFIRMING_HIDDEN);
        observe(s, 1_650, TARGET, 3, false, NONE, NONE, STOPPED); // A different window, even with empty bounds.
        reason(s, "ime-window-reappeared");

        s = visible();
        step(s, BorrowSession.MAX_AGE, TARGET, NONE, NONE, STOPPED);
        reason(s, "borrow-timeout");
        s = visible();
        step(s, BorrowSession.MAX_AGE - 100, TARGET, NONE, TEXT, CONFIRMING_HIDDEN);
        if (s.nextCheck() != BorrowSession.MAX_AGE) throw new AssertionError("deadline not capped");
        step(s, BorrowSession.MAX_AGE, TARGET, NONE, NONE, STOPPED);
        reason(s, "borrow-timeout");

        s = new BorrowSession(OWN, TARGET, NONE, 0);
        observe(s, 100, TARGET, TEXT, true, NONE, NONE, WAITING); // No old window, no new-window evidence.
        observe(s, 200, TARGET, TEXT, false, TEXT, NONE, WAITING); // New window exists but isn't visible yet.
        observe(s, 300, TARGET, TEXT, true, NONE, NONE, CONFIRMING_VISIBLE);
        observe(s, 600, TARGET, TEXT, true, NONE, NONE, VISIBLE);
        observe(s, 1_000, TARGET, TEXT, false, NONE, NONE, CONFIRMING_HIDDEN);
        observe(s, 1_649, TARGET, TEXT, false, NONE, NONE, CONFIRMING_HIDDEN);
        observe(s, 1_650, TARGET, TEXT, false, NONE, NONE, RETURN); // Window retained, but hidden.

        s = new BorrowSession(OWN, TARGET, NONE, 0);
        observe(s, 100, TARGET, TEXT, true, 3, NONE, WAITING); // Unrelated window addition.
        step(s, 200, OWN, NONE, NONE, STOPPED); // User took back control while waiting.
        reason(s, "selection-changed");
        System.out.println("BorrowSession tests passed");
    }

    private static BorrowSession start() { return new BorrowSession(OWN, TARGET, OLD, 0); }

    private static BorrowSession visible() {
        BorrowSession s = start();
        step(s, 200, TARGET, TEXT, NONE, CONFIRMING_VISIBLE);
        step(s, 499, TARGET, TEXT, NONE, CONFIRMING_VISIBLE);
        step(s, 500, TARGET, TEXT, NONE, VISIBLE);
        return s;
    }

    private static void step(BorrowSession s, long t, String selected, int visible, int removed,
                             BorrowSession.Phase expected) {
        observe(s, t, selected, visible, visible != NONE, NONE, removed, expected);
    }

    private static void observe(BorrowSession s, long t, String selected, int ime, boolean hasBounds,
                                int added, int removed, BorrowSession.Phase expected) {
        s.observe(t, selected, ime, hasBounds, added, removed);
        if (s.phase != expected) throw new AssertionError("At " + t + ": " + s.phase + " != " + expected);
    }

    private static void reason(BorrowSession s, String expected) {
        if (!expected.equals(s.stopReason)) throw new AssertionError(s.stopReason + " != " + expected);
    }
}
