package io.github.atfa.lazytype;

/**
 * 空格键长按接管的门槛：开关关时长按仍是连发空格，开时长按只触发一次录音。
 * 这里钉住「长按期间不产生空格」与「轻点不受影响」两条不变量。
 */
public final class SpaceHoldTest {
    public static void main(String[] args) {
        /* 关：与历史一致——第一次连发就是一次空格，松手不再补一次轻点。 */
        QuickRepeat off = new QuickRepeat();
        off.start();
        check(off.tick(), "开关关时长按应连发空格");
        check(!off.release(), "连发过的松手不能再补一次轻点");

        /* 开：长按被接管，cancel 之后不再 tick（不产生空格），松手也不算轻点。 */
        QuickRepeat on = new QuickRepeat();
        on.start();
        on.cancel();
        check(!on.tick(), "被接管的按键不能再连发空格");
        check(!on.release(), "被接管后松手不是一次轻点");

        /* 轻点始终是轻点：按下即松开走一次 performClick。 */
        QuickRepeat tap = new QuickRepeat();
        tap.start();
        check(tap.release(), "轻点空格必须仍是一次点击");

        /* 长按门槛不能短于常规长按：短于此值会被当成手抖而不是「想说话」。 */
        check(QuickRepeat.INITIAL_MS >= 350, "长按门槛短于 350ms");
        System.out.println("SpaceHold tests passed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
