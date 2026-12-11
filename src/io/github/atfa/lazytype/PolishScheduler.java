package io.github.atfa.lazytype;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Splits the recognized text into rewrite units and caches what the model already rewrote.
 * Cache keys are the exact recognized unit, so a revised transcript simply misses and is rewritten:
 * the text that reaches the editor is always a plain concatenation of the units that were recognized,
 * which is what lets the IME swap the whole string back without guessing offsets.
 */
final class PolishScheduler {
    /** A unit shorter than this is not worth a 400 ms model call. */
    static final int MIN_UNIT = 6;
    /**
     * Rambling speech may produce no punctuation at all; this keeps a unit short enough to rewrite live.
     * The cut is counted from the start of the text, so growing the transcript does not move earlier cuts.
     * Commas are deliberately not split points: the recognizer moves them between passes, which would
     * invalidate polish that was already finished while the user was speaking.
     */
    static final int HARD_CUT = 34;
    /** Three minutes of speech is roughly 30 units; keeping them all avoids dropping polish near the end. */
    private static final int CACHE = 40;

    private final Map<String, String> polished = new LinkedHashMap<String, String>(CACHE * 2, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > CACHE;
        }
    };

    /** Units concatenate back to the input exactly, including the unfinished tail. */
    static List<String> units(String text) {
        List<String> units = new ArrayList<>();
        if (text == null) return units;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean sentence = c == '。' || c == '！' || c == '？' || c == '；' || c == '\n'
                    || c == '!' || c == '?' || c == ';';
            if (sentence || i + 1 - start >= HARD_CUT) {
                units.add(text.substring(start, i + 1));
                start = i + 1;
            }
        }
        if (start < text.length()) units.add(text.substring(start));
        return units;
    }

    /** True when a unit ends a sentence or clause and is long enough to rewrite on its own. */
    static boolean ready(String unit) {
        if (unit == null || unit.codePointCount(0, unit.length()) < MIN_UNIT) return false;
        char last = unit.charAt(unit.length() - 1);
        return last == '。' || last == '！' || last == '？' || last == '；' || last == '\n'
                || last == '!' || last == '?' || last == ';';
    }

    /** One unit as it will be written, plus whether the model already rewrote it (the preview colours both). */
    static final class Merged {
        final String text;
        final boolean polished;
        Merged(String text, boolean polished) { this.text = text; this.polished = polished; }
    }

    /** Recognized text with every already-rewritten unit swapped in; everything else stays as recognized. */
    synchronized String merge(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (Merged unit : merged(text)) out.append(unit.text);
        return out.toString();
    }

    synchronized List<Merged> merged(String text) {
        List<Merged> parts = new ArrayList<>();
        for (String unit : units(text)) {
            String done = polished.get(unit);
            parts.add(new Merged(done == null ? unit : done, done != null));
        }
        return parts;
    }

    /** Units that still need a rewrite, in order; with {@code tail} the unfinished fragment is included too. */
    synchronized List<String> missing(String text, boolean tail) {
        List<String> missing = new ArrayList<>();
        List<String> units = units(text);
        for (int i = 0; i < units.size(); i++) {
            String unit = units.get(i);
            boolean last = i == units.size() - 1;
            if (polished.containsKey(unit)) continue;
            if (!ready(unit) && !(tail && last)) continue;
            missing.add(unit);
        }
        return missing;
    }

    /** The unit that precedes {@code unit} in this text, as recognized + rewritten, for one turn of context. */
    synchronized String[] context(String text, String unit) {
        List<String> units = units(text);
        int index = units.indexOf(unit);
        if (index <= 0) return new String[]{"", ""};
        String before = units.get(index - 1);
        String after = polished.get(before);
        return new String[]{before, after == null ? "" : after};
    }

    synchronized void keep(String source, String result) {
        if (source == null || source.isEmpty() || result == null || result.isEmpty()) return;
        if (source.equals(result)) return;
        polished.put(source, result);
    }

    synchronized void clear() { polished.clear(); }
}
