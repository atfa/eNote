package io.github.atfa.lazytype;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public final class KeyChoicesTest {
    public static void main(String[] args) {
        check("1".equals(KeyChoices.digitFor("q")));
        check("7".equals(KeyChoices.digitFor("U")));
        check("0".equals(KeyChoices.digitFor("p")));
        check(KeyChoices.digitFor("a") == null && KeyChoices.digitFor("m") == null);
        check(KeyChoices.digitFor("1") == null && KeyChoices.digitFor("") == null);

        // English keeps the single ASCII corner symbol it always had.
        String[] top = KeyChoices.choices("Q", "1", KeyChoices.symbolsFor("Q", true), "q");
        check(Arrays.equals(top, new String[]{"Q", "1", "%", "q"}));
        check(top[KeyChoices.defaultIndex(top)].equals("1"));
        String[] home = KeyChoices.choices("A", null, KeyChoices.symbolsFor("A", true), "a");
        check(Arrays.equals(home, new String[]{"A", "@", "a"}));
        check(home[KeyChoices.defaultIndex(home)].equals("@"));

        // Chinese leads with the full-width mark and keeps the ASCII one behind it.
        check(Arrays.equals(KeyChoices.symbolsFor("Z", false), new String[]{"、", "*"}));
        check(Arrays.equals(KeyChoices.symbolsFor("Z", true), new String[]{"*"}));
        check(Arrays.equals(KeyChoices.symbolsFor("N", false), new String[]{"！", "!"}));
        check(Arrays.equals(KeyChoices.symbolsFor("X", false), new String[]{"“", "”", "\""}));
        check(Arrays.equals(KeyChoices.symbolsFor("W", false), new String[]{"、", "\\"}));
        check(Arrays.equals(KeyChoices.symbolsFor("Q", false), new String[]{"％", "%"}));
        // A digit-layer symbol has no offer of its own, so it never opens a picker.
        check(KeyChoices.symbolsFor("%", false).length == 0);
        check(KeyChoices.symbol("V").equals(":") && KeyChoices.symbol("n").equals("!"));
        // M owns the hardware's question/slash key, so both modes reach the slash.
        check(Arrays.equals(KeyChoices.symbolsFor("M", true), new String[]{"?", "/"}));
        check(Arrays.equals(KeyChoices.symbolsFor("M", false), new String[]{"？", "/", "?"}));
        check(KeyChoices.symbol("m").equals("?"));

        // Every letter has an offer, the two modes differ, and no key repeats one of its own.
        for (int row = 1; row <= 3; row++) {
            for (String key : KeyboardLayout.row(row, false, false)) {
                String[] chinese = KeyChoices.symbolsFor(key, false);
                check(chinese.length >= 1 && chinese.length <= 3);
                check(chinese[0].length() == 1 && !chinese[0].equals(KeyChoices.symbolsFor(key, true)[0]));
                Set<String> once = new HashSet<>(Arrays.asList(chinese));
                check(once.size() == chinese.length);
            }
        }

        // The bottom pair follows the language the keyboard is in, not the digit layer.
        check(KeyChoices.comma(false).equals("，") && KeyChoices.comma(true).equals(","));
        check(KeyChoices.period(false).equals("。") && KeyChoices.period(true).equals("."));
        String[] locked = KeyChoices.shiftPunctuation();
        check(locked.length == 10);
        check(String.join("", locked).equals("！＠＃￥％…＆＊（）"));

        check(KeyChoices.pickerIndex(0f, 20f, 4) == 1);
        check(KeyChoices.pickerIndex(20f, 20f, 4) == 2);
        check(KeyChoices.pickerIndex(-20f, 20f, 4) == 0);
        check(KeyChoices.pickerIndex(200f, 20f, 4) == 3);
        check(KeyChoices.pickerIndex(-200f, 20f, 3) == 0);
        System.out.println("KeyChoices tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected key choice");
    }
}
