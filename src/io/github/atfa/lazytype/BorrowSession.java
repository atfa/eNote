package io.github.atfa.lazytype;

/** Main-thread state machine. No editor data, Android objects, or persisted state. */
final class BorrowSession {
    static final int NONE = -1;
    static final long APPEAR_TIMEOUT = 7_000, MAX_AGE = 120_000;
    static final long PRESENT_STABLE = 300, ABSENT_STABLE = 650;

    enum Phase { WAITING, CONFIRMING_VISIBLE, VISIBLE, CONFIRMING_HIDDEN, RETURN, STOPPED }

    final String own, target;
    final int originalWindow;
    final long startedAt;
    Phase phase = Phase.WAITING;
    String stopReason;
    private int targetWindow = NONE, addedIme = NONE;
    private boolean targetSelected;
    private long verifyAt, visibleRecheckAt;

    BorrowSession(String own, String target, int originalWindow, long now) {
        this.own = own;
        this.target = target;
        this.originalWindow = originalWindow;
        this.startedAt = now;
    }

    void observe(long now, String selected, int ime, boolean hasBounds, int addedWindow, int removedWindow) {
        if (phase == Phase.RETURN || phase == Phase.STOPPED) return;
        if (now - startedAt >= MAX_AGE) {
            stop("borrow-timeout");
        } else if (awaitingAppearance() && now - startedAt >= APPEAR_TIMEOUT) {
            stop("appearance-timeout");
        } else if (!target.equals(selected)) {
            if (!(phase == Phase.WAITING && !targetSelected && own.equals(selected))) stop("selection-changed");
        } else if (phase == Phase.WAITING) {
            targetSelected = true;
            if (removedWindow == addedIme) addedIme = NONE;
            if (ime != NONE && addedWindow == ime && removedWindow != ime) addedIme = ime;
            // With no old anchor, insist on a witnessed new IME window, not just a later snapshot.
            boolean newWindow = originalWindow == NONE ? ime == addedIme : ime != originalWindow;
            if (ime != NONE && hasBounds && newWindow) {
                targetWindow = ime;
                verifyAt = now + PRESENT_STABLE;
                phase = Phase.CONFIRMING_VISIBLE;
            }
        } else if (phase == Phase.CONFIRMING_VISIBLE) {
            if (ime != targetWindow || !hasBounds || removedWindow == targetWindow) stop("unstable-appearance");
            else if (now >= verifyAt) phase = Phase.VISIBLE;
        } else if (phase == Phase.VISIBLE) {
            if (ime != NONE && ime != targetWindow) {
                stop("ime-window-replaced");
            } else if (keyboardHidden(ime, hasBounds)) {
                // An editor action can hide the keyboard without a matching window-removal event.
                // The caller still requires the original focused app window on each observation.
                verifyAt = now + ABSENT_STABLE;
                phase = Phase.CONFIRMING_HIDDEN;
            } else if (removedWindow == targetWindow) {
                // The removal event can arrive before the window snapshot catches up.
                visibleRecheckAt = now + PRESENT_STABLE;
            } else if (now >= visibleRecheckAt) {
                visibleRecheckAt = 0;
            }
        } else if (phase == Phase.CONFIRMING_HIDDEN) {
            if (!keyboardHidden(ime, hasBounds)) stop("ime-window-reappeared");
            else if (now >= verifyAt) phase = Phase.RETURN;
        }
    }

    private boolean keyboardHidden(int ime, boolean hasBounds) {
        return ime == NONE || (ime == targetWindow && !hasBounds);
    }

    boolean awaitingAppearance() {
        return phase == Phase.WAITING || phase == Phase.CONFIRMING_VISIBLE;
    }

    long nextCheck() {
        long deadline = startedAt + (awaitingAppearance() ? APPEAR_TIMEOUT : MAX_AGE);
        if (phase == Phase.CONFIRMING_VISIBLE || phase == Phase.CONFIRMING_HIDDEN) {
            return Math.min(deadline, verifyAt);
        }
        if (phase == Phase.VISIBLE && visibleRecheckAt != 0) return Math.min(deadline, visibleRecheckAt);
        return deadline;
    }

    private void stop(String reason) {
        stopReason = reason;
        phase = Phase.STOPPED;
    }
}
