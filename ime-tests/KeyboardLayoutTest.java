package io.github.atfa.lazytype;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Single column rows, and the split halves that repeat G and V on both sides. */
public final class KeyboardLayoutTest {
    public static void main(String[] args) {
        // 自动：够宽才分。
        check(!KeyboardLayout.split(0, KeyboardLayout.SPLIT_MIN_WIDTH_DP - 1));
        check(KeyboardLayout.split(0, KeyboardLayout.SPLIT_MIN_WIDTH_DP));
        // 强制单栏：再宽也不分。
        check(!KeyboardLayout.split(1, 2000));
        // 强制双栏：宽屏上分。
        check(KeyboardLayout.split(2, 800));
        // 窄屏上一律单栏，即使存过「强制双栏」：劈成两半的键窄到点不准。
        check(!KeyboardLayout.split(2, 320));
        check(!KeyboardLayout.split(2, KeyboardLayout.SPLIT_MIN_WIDTH_DP - 1));

        // 左右留白：按屏幕宽度百分比算，0% 时用最小内边距兜底。
        // 左右留白只在宽屏生效：窄屏一律 0，调用方据此不加内边距。
        check(KeyboardLayout.sideMarginPx(2000, 800, 5, 10) == 100);
        check(KeyboardLayout.sideMarginPx(1000, 600, 10, 10) == 100);
        check(KeyboardLayout.sideMarginPx(2000, 800, 0, 10) == 10);
        check(KeyboardLayout.sideMarginPx(2000, 800, 99, 10) == 400);
        check(KeyboardLayout.sideMarginPx(100, 40, 5, 10) == 0);
        // 竖屏手机与折叠屏未展开：宽度不到 600dp，留白为 0。
        check(KeyboardLayout.sideMarginPx(1080, 393, 5, 10) == 0);
        check(KeyboardLayout.sideMarginPx(2312, 808, 5, 10) == 116);
        // 横屏：够宽，留白生效。
        check(KeyboardLayout.sideMarginPx(2504, 875, 5, 10) == 125);

        check(Arrays.equals(KeyboardLayout.row(1, false, false), KeyboardLayout.ROW1));
        check(Arrays.equals(KeyboardLayout.row(2, false, true), KeyboardLayout.ROW2));
        check(KeyboardLayout.row(3, false, false).length == 7);

        String[] leftHome = KeyboardLayout.row(2, true, false);
        String[] rightHome = KeyboardLayout.row(2, true, true);
        check(leftHome.length == 5 && rightHome.length == 5);
        check(leftHome[4].equals("G") && rightHome[0].equals("G"));

        String[] leftBottom = KeyboardLayout.row(3, true, false);
        String[] rightBottom = KeyboardLayout.row(3, true, true);
        check(leftBottom.length == 4 && rightBottom.length == 4);
        check(leftBottom[3].equals("V") && rightBottom[0].equals("V"));

        check(Arrays.equals(KeyboardLayout.row(1, true, false), new String[]{"Q", "W", "E", "R", "T"}));
        check(Arrays.equals(KeyboardLayout.row(1, true, true), new String[]{"Y", "U", "I", "O", "P"}));

        // Every letter is reachable on each full band; only G and V are duplicated.
        Set<String> seen = new HashSet<>();
        for (int row = 1; row <= 3; row++) {
            for (String key : KeyboardLayout.row(row, true, false)) seen.add(key);
            for (String key : KeyboardLayout.row(row, true, true)) seen.add(key);
        }
        check(seen.size() == 26);
        check(duplicates() == 2);

        System.out.println("KeyboardLayout tests passed");
    }

    private static int duplicates() {
        int total = 0;
        for (int row = 1; row <= 3; row++) total += KeyboardLayout.row(row, true, false).length
                + KeyboardLayout.row(row, true, true).length;
        return total - 26;
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected keyboard layout");
    }
}
