package io.github.atfa.lazytype;

/** Which editors tell the truth about the text before the caret, and which only stage it. */
public final class EditorStagingTest {
    public static void main(String[] args) {
        // A terminal stages its buffer whether or not it reports a caret: the text lives behind it.
        check(LazyIme.staging("com.termux"));
        check(LazyIme.staging("com.termux.demo"));

        // Any other host reads its own text back, so an unconfirmed prefix means "not ours to change".
        check(!LazyIme.staging("com.android.chrome"));
        check(!LazyIme.staging(null));
        System.out.println("EditorStaging tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected editor verdict");
    }
}