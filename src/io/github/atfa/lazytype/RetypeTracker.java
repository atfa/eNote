package io.github.atfa.lazytype;

import java.util.HashMap;
import java.util.Map;

/**
 * Tells a local fix ("delete the wrong letter, type the right one") apart from a wipe ("clear what
 * I typed and start over").
 *
 * <p>Deleting and retyping is the strongest correction signal there is: the user rejected what they
 * saw without picking anything from our list, so either our suggestion was wrong or we never
 * offered the right one. It has to be attributed carefully, because the same key deletes both a
 * mistake and a whole abandoned word:
 *
 * <ul>
 *   <li>Deleting to an <em>empty</em> input is a wipe — nothing is learned.
 *   <li>A run longer than {@link #MAX_RUN} is a wipe too: people retype a letter or two, they do not
 *       delete eight characters to fix one.
 *   <li>Only a letter typed back into the <em>same slot</em> with a <em>different</em> value is a
 *       correction; retyping the identical letter says nothing about either one.
 * </ul>
 *
 * <p>Indices are buffer positions, so the tracker is reset whenever the buffer is rewritten for
 * reasons other than typing (a partial commit, a clear).
 */
final class RetypeTracker {
    /** Above this many consecutive deletions it is a wipe, not a local fix. */
    static final int MAX_RUN = 6;

    private final Map<Integer, Character> deleted = new HashMap<>();
    private int run;

    /** Records a deletion at {@code index}; the slot may still be retyped. */
    void onDelete(int index, char removed) {
        run++;
        if (run > MAX_RUN) {
            // Too long to be one letter fixed: the user is rewriting, not correcting.
            deleted.clear();
            return;
        }
        deleted.put(index, removed);
    }

    /**
     * Records a letter typed at {@code index}.
     *
     * @return the letter this slot held before the deletions, when the user replaced it; {@code 0}
     *     when this is fresh typing rather than a replacement.
     */
    char onType(int index, char typed) {
        run = 0;
        Character removed = deleted.remove(index);
        if (removed == null || removed == typed) return 0;
        return removed;
    }

    /** The input was emptied: an abandoned word, not a correction. */
    void onWipe() {
        deleted.clear();
        run = 0;
    }

    /** The buffer was rewritten for another reason; drop every stale index. */
    void reset() {
        deleted.clear();
        run = 0;
    }

    int runLength() {
        return run;
    }

    boolean isEmpty() {
        return deleted.isEmpty();
    }

    /** One entry per slot the user may still retype, for tests and diagnostics. */
    Map<Integer, Character> pending() {
        return new HashMap<>(deleted);
    }}
