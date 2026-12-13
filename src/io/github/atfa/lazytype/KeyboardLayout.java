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

    /**
     * 键盘左右留白（像素）。按屏幕宽度的百分比算，但不低于一个最小内边距：
     * 0% 时按键会贴到屏幕边缘，圆角被切掉，所以留 minPx 兜底。
     */
    static int sideMarginPx(int widthPx, int percent, int minPx) {
        return Math.max(minPx, Math.round(widthPx * Math.max(0, Math.min(20, percent)) / 100f));
    }

    /**
     * 是否左右分栏。mode 0 = 自动，1 = 强制单栏，2 = 强制双栏。
     *
     * 强制双栏也要求屏幕够宽：窄屏上把四排键各劈成两半，每个键会窄到无法点准，
     * 这不是「用户选了就照做」的问题，而是选了也用不了。窄屏上存过 2 的（换机、
     * 从宽屏设备同步过来）一律按单栏走，界面上那一档也会显示为不可用。
     */
    static boolean split(int mode, int widthDp) {
        if (mode == 1) return false;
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
