package io.github.atfa.lazytype;

public final class PolishEngineTest {
    public static void main(String[] args) {
        // Level 0 is the off state, and it must stay off for every editor kind.
        check(PolishEngine.effective(PolishEngine.OFF, true) == PolishEngine.OFF);
        check(PolishEngine.effective(PolishEngine.OFF, false) == PolishEngine.OFF);
        check(PolishEngine.effective(-5, true) == PolishEngine.OFF);

        // Strong still falls back to medium in a single-line field; light is untouched.
        check(PolishEngine.effective(PolishEngine.LIGHT, false) == PolishEngine.LIGHT);
        check(PolishEngine.effective(PolishEngine.MEDIUM, false) == PolishEngine.MEDIUM);
        check(PolishEngine.effective(PolishEngine.STRONG, false) == PolishEngine.MEDIUM);
        check(PolishEngine.effective(PolishEngine.STRONG, true) == PolishEngine.STRONG);
        check(PolishEngine.effective(99, true) == PolishEngine.STRONG);

        check(PolishEngine.rulesName(0).equals("不润色"));
        check(PolishEngine.rulesName(1).equals("纠错"));
        check(PolishEngine.rulesName(2).equals("整理"));
        check(PolishEngine.rulesName(3).equals("重写"));

        // The three levels were re-worded because the model drifted: it invented content and once printed
        // the rule text back. Every level above off must keep the two clauses that fight that, the
        // length cap and "start with the result", or the study in docs/polish-model-study.md regresses.
        for (int level = 1; level <= PolishEngine.MAX; level++) {
            String rules = PolishEngine.rules(level);
            check(rules.startsWith("你是"));
            check(rules.contains("第一个字就是结果本身"));
            check(rules.contains("不超过原文"));
            check(rules.contains("不要复述"));
        }
        check(PolishEngine.rules(0).isEmpty());
        check(!PolishEngine.rules(PolishEngine.LIGHT).isEmpty());
        // A user's edited prompt wins; blank or whitespace-only means "no edit", so the dialog's
        // empty field is the reset gesture rather than a prompt that sends nothing.
        check(PolishEngine.rules("  ", PolishEngine.MEDIUM).equals(PolishEngine.rules(PolishEngine.MEDIUM)));
        check(PolishEngine.rules(null, PolishEngine.STRONG).equals(PolishEngine.rules(PolishEngine.STRONG)));
        check(PolishEngine.rules("只补标点。", PolishEngine.LIGHT).equals("只补标点。"));
        check(PolishEngine.rules("", PolishEngine.OFF).isEmpty());

        System.out.println("PolishEngine tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected polish level mapping");
    }
}
