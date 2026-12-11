package io.github.atfa.lazytype;

import java.text.BreakIterator;
import java.util.Locale;

/** Plans selection expansion around the caret that began the sequence. */
final class SelectionCycle {
    static final class Range {
        final int start, end;
        private final int anchor, level, textLength;

        Range(int start, int end, int anchor, int level, int textLength) {
            this.start = start;
            this.end = end;
            this.anchor = anchor;
            this.level = level;
            this.textLength = textLength;
        }

        boolean all() { return level == 3; }

        private boolean matches(int start, int end) {
            return this.start == Math.min(start, end) && this.end == Math.max(start, end);
        }
    }

    private Range last;

    Range next(String text, int start, int end) {
        int length = text.length();
        if (length == 0 || start < 0 || end < 0 || start > length || end > length) return null;
        boolean continuing = last != null && last.textLength == length && last.matches(start, end);
        int anchor = continuing ? last.anchor : end;
        int level = continuing ? Math.min(3, last.level + 1) : 1;
        if (level == 3) return new Range(0, length, anchor, level, length);

        int left = anchor, right = anchor;
        while (left > 0 && !paragraphBreak(text.charAt(left - 1))) left--;
        while (right < length && !paragraphBreak(text.charAt(right))) right++;
        if (level == 2) return new Range(left, right, anchor, level, length);

        String paragraph = text.substring(left, right);
        int caret = anchor - left;
        BreakIterator sentences = BreakIterator.getSentenceInstance(Locale.ROOT);
        sentences.setText(paragraph);
        int sentenceStart = 0;
        int sentenceEnd = sentences.next();
        while (sentenceEnd != BreakIterator.DONE && sentenceEnd <= caret && sentenceEnd < paragraph.length()) {
            sentenceStart = sentenceEnd;
            sentenceEnd = sentences.next();
        }
        if (sentenceEnd == BreakIterator.DONE) sentenceEnd = paragraph.length();
        while (sentenceStart < sentenceEnd && Character.isWhitespace(paragraph.charAt(sentenceStart))) sentenceStart++;
        while (sentenceEnd > sentenceStart && Character.isWhitespace(paragraph.charAt(sentenceEnd - 1))) sentenceEnd--;
        return new Range(left + sentenceStart, left + sentenceEnd, anchor, level, length);
    }

    void applied(Range range) { last = range; }

    void observe(int start, int end) {
        if (last != null && !last.matches(start, end)) reset();
    }

    void reset() { last = null; }

    private static boolean paragraphBreak(char c) {
        return c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029';
    }
}
