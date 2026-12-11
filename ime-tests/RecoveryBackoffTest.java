package io.github.atfa.lazytype;

public final class RecoveryBackoffTest {
    public static void main(String[] args) {
        RecoveryBackoff b = new RecoveryBackoff();
        delay(b, 0, 1_000);
        delay(b, 10, 2_000); // Brief success must not replenish the budget.
        delay(b, 0, 4_000);
        delay(b, RecoveryBackoff.STABLE_MS - 1, 8_000);
        delay(b, 0, RecoveryBackoff.EXHAUSTED);
        delay(b, 0, RecoveryBackoff.EXHAUSTED);
        if (b.attempts() != 4) throw new AssertionError("Budget should remain capped");
        b.reset(); // A genuine new system binding or authorization change.
        delay(b, 0, 1_000);
        delay(b, RecoveryBackoff.STABLE_MS, 1_000);
        delay(b, 0, 2_000);
        System.out.println("RecoveryBackoff tests passed");
    }

    private static void delay(RecoveryBackoff backoff, long healthyFor, long expected) {
        long result = backoff.afterFailure(healthyFor);
        if (result != expected) throw new AssertionError(result + " != " + expected);
    }
}
