package io.github.atfa.lazytype;

import java.util.List;

public final class PolishSchedulerTest {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static void equal(Object got, Object want) {
        if (!got.equals(want)) throw new AssertionError("[" + got + "] != [" + want + "]");
    }

    public static void main(String[] args) {
        // Units rebuild the input byte for byte, which is what lets the IME swap the whole string back.
        String text = "嗯那个我们今天下午三点开会吧然后把上周的报表也带上。第二件事呢是报销。";
        List<String> units = PolishScheduler.units(text);
        StringBuilder rebuilt = new StringBuilder();
        for (String unit : units) rebuilt.append(unit);
        equal(rebuilt.toString(), text);
        equal(units.size(), 2);

        // A rambling clause without punctuation is still cut, and commas never move a boundary.
        String longClause = "我先说一下这个季度的整体情况，然后呢再从三个方面分别讲一下具体的进展和安排";
        check(PolishScheduler.units(longClause).size() >= 2);
        String withComma = "我先说一下这个季度的整体情况，";
        equal(PolishScheduler.units(withComma).size(), 1);
        check(PolishScheduler.ready(withComma) == false);

        // Only finished, long enough units are sent to the model; the tail waits for the next pause.
        String partial = "我们今天下午三点开会，把上周";
        List<String> missing = new PolishScheduler().missing(partial, false);
        for (String unit : missing) check(PolishScheduler.ready(unit));

        PolishScheduler scheduler = new PolishScheduler();
        scheduler.keep("我们今天下午三点开会，", "我们今天下午三点开会，");
        equal(scheduler.merge(partial), partial);

        scheduler.keep("把上周", "把上周");                 // identical result is not cached as a rewrite
        equal(scheduler.merge("把上周"), "把上周");

        scheduler.keep("把上周", "并把上周的");
        equal(scheduler.merge("把上周"), "并把上周的");
        // A revised transcript no longer matches the cached unit, so it is rewritten instead of reused.
        equal(scheduler.merge("把上月"), "把上月");

        // Merge keeps raw text when nothing is cached yet.
        PolishScheduler empty = new PolishScheduler();
        equal(empty.merge("随便一句话。"), "随便一句话。");
        // The preview needs to know which units are already rewritten.
        PolishScheduler colored = new PolishScheduler();
        String first = "嗯那个我们今天下午三点钟准时开始开会了。";
        String second = "把上周的报表也带上。";
        colored.keep(first, "我们今天下午三点钟准时开始开会了。");
        colored.keep(second, "把上周的报表带上。");
        java.util.List<PolishScheduler.Merged> parts = colored.merged(first + second + "我们");
        equal(parts.size(), 3);
        check(parts.get(0).polished);
        check(parts.get(1).polished);
        check(!parts.get(2).polished);
        equal(parts.get(1).text, "把上周的报表带上。");

        // Strong only applies to multi-line editors; single-line fields degrade to medium.
        equal(PolishEngine.effective(3, true), 3);
        equal(PolishEngine.effective(3, false), 2);
        equal(PolishEngine.effective(2, false), 2);
        equal(PolishEngine.effective(1, false), 1);
        equal(PolishEngine.effective(1, true), 1);
        equal(PolishEngine.effective(9, true), 3);
        equal(PolishEngine.effective(0, true), 0);
        System.out.println("PolishScheduler tests passed");
    }
}
