package io.github.atfa.lazytype;

/**
 * Touch offsets for the letters currently in the buffer, as one-sided promotion for neighbours.
 *
 * <p>A key press tells us which letter the engine must decode. Where the finger actually landed
 * tells us something the letter cannot: "w" typed while the thumb sat towards "e" is a different
 * observation from "w" typed dead centre. This class turns that offset into a cost bonus for the
 * neighbouring letter, in the same integer scale the repair generator already uses.
 *
 * <p>The evidence is deliberately one-sided: it can only promote a neighbour, never demote the
 * letter that was typed. A wrong key is usually pressed squarely on the wrong key (the finger went
 * to "w" when the user meant "e"), so treating a centred touch as evidence against the repair would
 * suppress exactly the most common kind of typo.
 *
 * <p>Offsets are normalised to key units, so the same numbers work across key shapes, themes and
 * orientation: {@code dx} is measured against the key width, {@code dy} against the key height.
 */
final class TouchEvidence implements PinyinRepair.TouchPrior {
    /**
     * Spread of a deliberate press around the key centre, in key units.
     *
     * <p>Calibrated, not guessed: under a 40/60 slip-vs-wrong-key mixture the offline harness
     * (tools/pinyin-corrector/product_path.py --touch mix) improves with a smaller sigma, and the
     * curve flattens between (0.25, 8) and (0.2, 12). This is the conservative end of that plateau.
     */
    static final float DEFAULT_SIGMA = 0.25f;
    /** Cost units per e-fold of likelihood. Comparable to the generator's own edit priors. */
    static final float DEFAULT_WEIGHT = 8f;

    private final float sigma;
    private final float weight;
    /** Horizontal offset of each keyboard row, matching PinyinRepair's neighbour table. */
    private static final float[] ROW_OFFSET = {0f, 0.5f, 1.5f};

    TouchEvidence() {
        this(DEFAULT_SIGMA, DEFAULT_WEIGHT);
    }

    /** Tooling constructor: lets the offline study sweep the two shape parameters. */
    TouchEvidence(float sigma, float weight) {
        this.sigma = sigma;
        this.weight = weight;
    }

    private float[] dx = new float[8];
    private float[] dy = new float[8];
    private int size;

    /** Records the offset of the press that produced the letter now at {@code index}. */
    void record(int index, float deltaX, float deltaY) {
        if (index < 0) return;
        if (index >= dx.length) {
            dx = java.util.Arrays.copyOf(dx, Math.max(index + 1, dx.length * 2));
            dy = java.util.Arrays.copyOf(dy, Math.max(index + 1, dy.length * 2));
        }
        dx[index] = deltaX;
        dy[index] = deltaY;
        size = Math.max(size, index + 1);
    }

    /** Drops evidence for everything from {@code index} onward, after an edit or a commit. */
    void truncate(int index) {
        size = Math.max(0, Math.min(size, index));
    }

    /** Drops the first {@code count} entries, after a partial commit removes that prefix. */
    void dropFront(int count) {
        if (count <= 0) return;
        if (count >= size) {
            size = 0;
            return;
        }
        System.arraycopy(dx, count, dx, 0, size - count);
        System.arraycopy(dy, count, dy, 0, size - count);
        size -= count;
    }

    void clear() {
        size = 0;
    }

    boolean isEmpty() {
        return size == 0;
    }

    @Override public int cost(int position, char from, char to) {
        if (position < 0 || position >= size || from == to) return 0;
        float[] fromCentre = centre(from);
        float[] toCentre = centre(to);
        if (fromCentre == null || toCentre == null) return 0;
        float touchX = dx[position];
        float touchY = dy[position];
        // The offset is relative to the typed key's centre, so the vector to the other key's centre
        // is the only origin needed: distance = |offset - centreDelta|.
        float deltaX = touchX - (toCentre[0] - fromCentre[0]);
        float deltaY = touchY - (toCentre[1] - fromCentre[1]);
        float toDistance = deltaX * deltaX + deltaY * deltaY;
        float fromDistance = touchX * touchX + touchY * touchY;
        // Only promote: a touch nearer the typed key yields a positive difference and no bonus.
        return Math.min(0, Math.round(weight * (toDistance - fromDistance) / (2f * sigma * sigma)));
    }

    /** Centre of {@code key} in key units; the touch offset is relative to the typed key's centre. */
    private static float[] centre(char key) {
        char lower = Character.toLowerCase(key);
        String[][] rows = {KeyboardLayout.ROW1, KeyboardLayout.ROW2, KeyboardLayout.ROW3};
        for (int row = 0; row < rows.length; row++) {
            for (int column = 0; column < rows[row].length; column++) {
                if (Character.toLowerCase(rows[row][column].charAt(0)) != lower) continue;
                return new float[] {column + ROW_OFFSET[row], row};
            }
        }
        return null;
    }
}