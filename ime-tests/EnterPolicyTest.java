package io.github.atfa.lazytype;

public final class EnterPolicyTest {
    public static void main(String[] args) {
        // Multi-line editors always get a newline, whatever they advertise.
        check(EnterPolicy.preferNewline(true, 0));
        check(EnterPolicy.preferNewline(true, 4));
        check(EnterPolicy.preferNewline(true, EnterPolicy.NONE));
        // Single-line without a real action must not be "performed": that is what collapsed the keyboard.
        check(EnterPolicy.preferNewline(false, EnterPolicy.UNSPECIFIED));
        check(EnterPolicy.preferNewline(false, EnterPolicy.NONE));
        // Explicit actions only on single-line fields.
        check(!EnterPolicy.preferNewline(false, 4));
        check(!EnterPolicy.preferNewline(false, 3));
        check(!EnterPolicy.preferNewline(false, 6));
        check(EnterPolicy.label(false, 3).equals("发送"));
        check(EnterPolicy.label(false, 2).equals("完成"));
        check(EnterPolicy.label(false, EnterPolicy.UNSPECIFIED).equals("↵"));
        check(EnterPolicy.label(true, 3).equals("↵"));
        System.out.println("EnterPolicy tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected enter policy");
    }
}
