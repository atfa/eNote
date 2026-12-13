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
     * 键盘左右留白（像素）。
     *
     * 只在宽屏生效：竖屏手机、折叠屏未展开时，键盘本来就该贴满宽度，再缩进只会让每个键
     * 更窄。留白是为横屏与展开后的大屏准备的——那时候一整排键横跨 800dp 以上，手指够不到
     * 两端，两侧留白把键盘收到拇指范围内才有意义。阈值与分栏共用 SPLIT_MIN_WIDTH_DP。
     *
     * 宽屏上按屏幕宽度的百分比算，但不低于一个最小内边距：0% 时按键会贴到屏幕边缘，
     * 圆角被切掉，所以留 minPx 兜底。
     */
    static int sideMarginPx(int widthPx, int widthDp, int percent, int minPx) {
        if (widthDp < SPLIT_MIN_WIDTH_DP) return 0;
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
