package io.github.atfa.lazytype;

import java.util.ArrayList;
import java.util.List;

/** Sentence → paragraph → everything, anchored on the caret that started the sequence. */
public final class SelectionCycleTest {
    public static void main(String[] args) {
        String text = "第一句。第二句！第三句？\n第二段第一句。第二段第二句。";
        int second = text.indexOf("第二句") + 1;
        SelectionCycle cycle = new SelectionCycle();

        SelectionCycle.Range sentence = cycle.next(text, second, second);
        check(sentence != null && sentence.all() == false);
        check(text.substring(sentence.start, sentence.end).equals("第二句！"));
        cycle.applied(sentence);

        SelectionCycle.Range paragraph = cycle.next(text, sentence.start, sentence.end);
        check(text.substring(paragraph.start, paragraph.end).equals("第一句。第二句！第三句？"));
        cycle.applied(paragraph);

        SelectionCycle.Range all = cycle.next(text, paragraph.start, paragraph.end);
        check(all.all() && all.start == 0 && all.end == text.length());
        cycle.applied(all);

        // Past the last level the cycle stays on "everything" instead of wrapping to a single sentence.
        SelectionCycle.Range again = cycle.next(text, all.start, all.end);
        check(again.all());

        // A caret that moved outside the cycle starts a new sentence selection.
        SelectionCycle fresh = new SelectionCycle();
        SelectionCycle.Range first = fresh.next(text, 1, 1);
        check(text.substring(first.start, first.end).equals("第一句。"));
        fresh.applied(first);
        fresh.observe(second, second);
        SelectionCycle.Range restarted = fresh.next(text, second, second);
        check(text.substring(restarted.start, restarted.end).equals("第二句！"));

        // Leading and trailing whitespace never enters the sentence range.
        String spaced = "  hello there.  next one.  ";
        SelectionCycle spacedCycle = new SelectionCycle();
        SelectionCycle.Range word = spacedCycle.next(spaced, 3, 3);
        check(spaced.substring(word.start, word.end).equals("hello there."));

        // A caret at the very end picks the last sentence; empty text has nothing to select.
        SelectionCycle tail = new SelectionCycle();
        SelectionCycle.Range last = tail.next(spaced, spaced.length(), spaced.length());
        check(spaced.substring(last.start, last.end).equals("next one."));
        check(new SelectionCycle().next("", 0, 0) == null);
        check(new SelectionCycle().next(text, -1, 0) == null);

        // Each paragraph is independent: the paragraph level never crosses a newline.
        SelectionCycle secondParagraph = new SelectionCycle();
        int inSecond = text.indexOf("第二段第二句") + 2;
        SelectionCycle.Range s2 = secondParagraph.next(text, inSecond, inSecond);
        check(text.substring(s2.start, s2.end).equals("第二段第二句。"));
        secondParagraph.applied(s2);
        SelectionCycle.Range p2 = secondParagraph.next(text, s2.start, s2.end);
        check(text.substring(p2.start, p2.end).equals("第二段第一句。第二段第二句。"));

        System.out.println("SelectionCycle tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected selection range");
    }
}
