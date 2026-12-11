package io.github.atfa.lazytype;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Ordering rules for the English completion strip: the closest, taught word wins. */
public final class EnglishCompletionsTest {
    public static void main(String[] args) {
        List<SimeEngine.Candidate> owned = list(
                candidate("ChatGPT", true), candidate("Chat", true), candidate("Cheap", true));
        List<SimeEngine.Candidate> model = list(
                candidate("Chair", false), candidate("Chat", false), candidate("Chatter", false));

        // A word one letter longer than the prefix outranks a longer word; a tie puts the taught
        // word first and falls back to A-Z. A word the prefix cannot reach never shows up.
        List<SimeEngine.Candidate> ranked = Composition.rankEnglish("ch", owned, model, 8);
        check(texts(ranked).equals(Arrays.asList("Chat", "Cheap", "Chair", "ChatGPT", "Chatter")));

        // A taught word keeps its slot when the model spells the same word; the duplicate is dropped.
        List<SimeEngine.Candidate> shared = Composition.rankEnglish("ca",
                list(candidate("Cat", true)), list(candidate("Cat", false), candidate("Cap", false)), 8);
        check(texts(shared).equals(Arrays.asList("Cat", "Cap")));
        check(shared.get(0).personal);

        // The strip stays bounded, and a word the prefix cannot reach never appears.
        check(Composition.rankEnglish("c", owned, model, 2).size() == 2);
        check(texts(Composition.rankEnglish("dz", owned, model, 8)).isEmpty());

        // Only a field that hides its text stays quiet: a visible password, or an editor that
        // advertises no type at all, may still be taught; an explicit opt-out always wins.
        int password = android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;
        int visible = android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        check(!Composition.learns(password, false));
        check(Composition.learns(visible, false));
        check(Composition.learns(android.text.InputType.TYPE_NULL, false));
        check(!Composition.learns(visible, true));

        // A completion that shares the typed head keeps those letters, case aside; a case-different
        // head still spells the word the screen already holds.
        check(LetterKeyboard.sharesHead("ter", "Termuxtation"));
        check(!LetterKeyboard.sharesHead("ter", "chair"));
        check(LetterKeyboard.spelled("ter", "Termuxtation").equals("termuxtation"));
        check(LetterKeyboard.spelled("termu", "Termuxtation").equals("termuxtation"));
        check(LetterKeyboard.spelled("ter", "chair").equals("chair"));
        System.out.println("EnglishCompletions tests passed");
    }

    private static SimeEngine.Candidate candidate(String text, boolean personal) {
        return new SimeEngine.Candidate(text, text, text.length(), new int[0], null, 0f, personal);
    }

    private static List<SimeEngine.Candidate> list(SimeEngine.Candidate... candidates) {
        return new ArrayList<>(Arrays.asList(candidates));
    }

    private static List<String> texts(List<SimeEngine.Candidate> candidates) {
        List<String> out = new ArrayList<>();
        for (SimeEngine.Candidate candidate : candidates) out.add(candidate.text);
        return out;
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected completion order");
    }
}