package io.github.atfa.lazytype;

/**
 * Letter rows for both keyboard shapes.
 *
 * A single column keeps the staggered QWERTY rows unchanged. On a wide screen the rows split into
 * two thumb-sized halves; the keys at the split point are repeated on both sides (G in the home row,
 * V in the bottom row) so neither hand has to reach across the gap.
 */
final class KeyboardLayout {
    /** Width at which the auto mode starts splitting: unfolded foldables and tablets. */
    static final int SPLIT_MIN_WIDTH_DP = 600;

    static final String[] ROW1 = {"Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"};
    static final String[] ROW2 = {"A", "S", "D", "F", "G", "H", "J", "K", "L"};
    static final String[] ROW3 = {"Z", "X", "C", "V", "B", "N", "M"};

    /** 0 auto, 1 single, 2 split. */
    static boolean split(int mode, int widthDp) {
        if (mode == 1) return false;
        if (mode == 2) return true;
        return widthDp >= SPLIT_MIN_WIDTH_DP;
    }

    /** Row 1-3 letters for one side; {@code right} is ignored in single-column mode. */
    static String[] row(int row, boolean split, boolean right) {
        String[] all = row == 1 ? ROW1 : row == 2 ? ROW2 : ROW3;
        if (!split) return all.clone();
        switch (row) {
            case 1: return right ? slice(all, 5, 10) : slice(all, 0, 5);
            case 2: return right ? slice(all, 4, 9) : slice(all, 0, 5);
            default: return right ? slice(all, 3, 7) : slice(all, 0, 4);
        }
    }

    private static String[] slice(String[] source, int from, int to) {
        String[] out = new String[to - from];
        System.arraycopy(source, from, out, 0, out.length);
        return out;
    }

    private KeyboardLayout() {}
}
