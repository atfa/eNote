package io.github.atfa.lazytype;

/** The row-0 default layout, and the microphone rule the keyboard now relies on. */
public final class KbSlotDefaultsTest {
    public static void main(String[] args) {
        QuickAction[] defaults = LetterKeyboard.KB_DEFAULTS;

        // The ten keys the user asked for, left to right.
        String[] wanted = {"SETTINGS", "MICROPHONE", "LANGUAGE", "STRENGTH", "SELECT",
                "COPY", "PASTE", "UNDO", "MICROPHONE", "COLLAPSE"};
        for (int i = 0; i < wanted.length; i++) {
            if (!defaults[i].id.equals(wanted[i]))
                throw new AssertionError("slot " + i + " is " + defaults[i].id + ", wanted " + wanted[i]);
        }

        // A row of ten is what the digit layer, the shift layer and the preview all assume.
        if (defaults.length != 10) throw new AssertionError("row 0 must carry ten slots");

        // Two live microphones: both are MICROPHONE, so both get wired and both must track state.
        int mics = 0;
        for (QuickAction action : defaults) if (action == QuickAction.MICROPHONE) mics++;
        if (mics != 2) throw new AssertionError("the layout carries " + mics + " microphones");

        // Every default is a real preset or symbol, never the placeholder that means "nothing here".
        for (QuickAction action : defaults) {
            if (action == QuickAction.HIDDEN) throw new AssertionError("a default slot is hidden");
            if (action.glyph.isEmpty()) throw new AssertionError("a default slot draws nothing");
        }

        // The old fixed-microphone index stays where pre-0.9.7 prefs expect it.
        if (LetterKeyboard.DEFAULT_MIC_SLOT != 8) throw new AssertionError("legacy mic slot moved");

        System.out.println("KbSlotDefaults tests passed");
    }
}