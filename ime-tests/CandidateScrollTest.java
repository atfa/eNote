package io.github.atfa.lazytype;

/** When the candidate strip may keep a swipe and when it has to start over. */
public final class CandidateScrollTest {
    public static void main(String[] args) {
        // Typing the same word further, or deleting back into it: keep the user's scroll offset.
        check(Composition.continuesBuffer("xiexin", "xiexinq"));
        check(Composition.continuesBuffer("xiexinq", "xiexin"));

        // A partial pick leaves the rest of the pinyin as a suffix — a different word, start over.
        check(!Composition.continuesBuffer("xiexin", "xin"));
        check(!Composition.continuesBuffer("yihan", "shen"));

        // Nothing shown yet, or a fresh word after a commit: start over.
        check(!Composition.continuesBuffer("", "ni"));
        check(!Composition.continuesBuffer(null, "ni"));
        check(!Composition.continuesBuffer("ni", ""));
        System.out.println("CandidateScroll tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected scroll verdict");
    }
}