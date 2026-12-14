package io.github.atfa.lazytype;

public final class QuickActionTest {
    public static void main(String[] args) {
        check(QuickAction.COUNT == 12);
        check(QuickAction.forSlot(0, "COMMA") == QuickAction.COMMA);
        check(QuickAction.forSlot(5, "DELETE") == QuickAction.DELETE);
        check(QuickAction.forSlot(0, null) == QuickAction.SWITCH_IME);
        check(QuickAction.forSlot(1, null).text.equals("！"));
        check(QuickAction.forSlot(2, null).text.equals("＠"));
        check(QuickAction.forSlot(3, null).text.equals("－"));
        check(QuickAction.forSlot(4, null).text.equals("？"));
        check(QuickAction.forSlot(5, null) == QuickAction.DELETE);
        check(QuickAction.forSlot(6, null) == QuickAction.PASTE);
        check(QuickAction.forSlot(7, null) == QuickAction.STRENGTH);
        check(QuickAction.forSlot(8, null).text.equals("／"));
        check(QuickAction.forSlot(9, null) == QuickAction.SPACE);
        check(QuickAction.forSlot(10, null).text.equals("。"));
        check(QuickAction.forSlot(11, null) == QuickAction.ENTER);
        check(QuickAction.forSlot(11, "HIDDEN") == QuickAction.HIDDEN);
        check(QuickAction.forSlot(1, "old-choice").text.equals("！"));
        check(QuickAction.forSlot(3, "SPACE").text.equals(" "));
        check(QuickAction.forSlot(9, "COMMA").text.equals("，"));
        check(!QuickAction.forSlot(8, "ENTER").repeats());
        check(!QuickAction.forSlot(0, "COLLAPSE").repeats());
        check(!QuickAction.forSlot(5, "SETTINGS").repeats());
        check(!QuickAction.forSlot(7, "HIDDEN").repeats());
        check(QuickAction.forSlot(7, "DELETE").repeats());
        check(QuickAction.forSlot(9, "SPACE").repeats());
        check(QuickAction.forSlot(1, "COPY") == QuickAction.COPY);
        check(QuickAction.forSlot(1, "PASTE") == QuickAction.PASTE);
        check(QuickAction.forSlot(1, "COPY").clipboard());
        check(QuickAction.forSlot(1, "PASTE").clipboard());
        check(!QuickAction.forSlot(1, "COMMA").clipboard());
        check(!QuickAction.forSlot(1, "COPY").repeats());
        check(QuickAction.forSlot(1, "STRENGTH") == QuickAction.STRENGTH);
        check(!QuickAction.forSlot(1, "STRENGTH").repeats());
        check(QuickAction.forSlot(1, "STRENGTH").text == null);
        check(QuickAction.strengthGlyph(0).equals("OFF"));
        check(QuickAction.strengthGlyph(-1).equals("OFF"));
        check(QuickAction.strengthGlyph(1).equals("纠错"));
        check(QuickAction.strengthGlyph(2).equals("整理"));
        check(QuickAction.strengthGlyph(3).equals("重写"));
        check(QuickAction.strengthGlyph(99).equals("重写"));
        check(!QuickAction.forSlot(1, "PASTE").repeats());
        check(QuickAction.forSlot(1, "COPY").text == null && QuickAction.forSlot(1, "PASTE").text == null);

        // Free-form symbols survive the trip through storage and stay repeatable.
        QuickAction arrow = QuickAction.symbol("≥");
        check(arrow.custom() && arrow.text.equals("≥") && arrow.glyph.equals("≥"));
        check(arrow.encode().equals("SYM:≥"));
        check(QuickAction.decode("SYM:≥").text.equals("≥"));
        check(QuickAction.forSlot(2, "SYM:※").text.equals("※"));
        check(QuickAction.forSlot(2, "SYM:※").repeats());
        check(!QuickAction.forSlot(2, "SYM:※").clipboard());
        check(QuickAction.symbol("").equals(QuickAction.HIDDEN) || QuickAction.symbol("") == QuickAction.HIDDEN);
        check(QuickAction.decode("SYM:®").encode().equals("SYM:®"));
        check(QuickAction.functions().size() == 18);
        check(QuickAction.decode("UNDO") == QuickAction.UNDO && !QuickAction.UNDO.repeats());
        check(QuickAction.decode("LEFT").movesCaret() && QuickAction.LEFT.repeats());
        check(QuickAction.CUT.clipboard() && QuickAction.SELECT_ALL.text == null);
        check(QuickAction.functions().contains(QuickAction.STRENGTH));
        check(QuickAction.functions().contains(QuickAction.SWITCH_IME));
        check(QuickAction.functions().contains(QuickAction.LANGUAGE));
        check(!QuickAction.LANGUAGE.repeats() && QuickAction.LANGUAGE.text == null);
        check(QuickAction.decode("LANGUAGE") == QuickAction.LANGUAGE);
        check(QuickAction.decode(QuickAction.MICROPHONE.encode()) == QuickAction.MICROPHONE);
        check(!QuickAction.MICROPHONE.repeats());
        check(QuickAction.keyboardFunctions().contains(QuickAction.MICROPHONE));
        check(!QuickAction.functions().contains(QuickAction.MICROPHONE));
        check(QuickAction.keyboardFunctions().contains(QuickAction.SELECT));
        check(!QuickAction.functions().contains(QuickAction.SELECT));
        check(QuickAction.decode("SELECT") == QuickAction.SELECT && !QuickAction.SELECT.repeats());
        check(QuickAction.SELECT.text == null && !QuickAction.SELECT.clipboard());
        check(QuickAction.forSlot(1, "SWITCH_IME") == QuickAction.SWITCH_IME);
        check(!QuickAction.forSlot(1, "SWITCH_IME").repeats());
        check(QuickAction.forSlot(1, "SWITCH_IME").text == null);

        // 同一个键两个名字：底部键盘叫它要去的悬浮面板，悬浮面板叫它要回的键盘。
        check(QuickAction.decode("TOGGLE_PANEL") == QuickAction.TOGGLE_PANEL);
        check(QuickAction.TOGGLE_PANEL.labelFor(false).equals("切换悬浮"));
        check(QuickAction.TOGGLE_PANEL.labelFor(true).equals("切换键盘"));
        check(QuickAction.COLLAPSE.labelFor(true).equals("收起键盘"));
        check(QuickAction.SWITCH_IME.labelFor(true).equals("三方键盘"));
        check(!QuickAction.TOGGLE_PANEL.repeats() && QuickAction.TOGGLE_PANEL.text == null);
        check(!QuickAction.TOGGLE_PANEL.clipboard() && !QuickAction.TOGGLE_PANEL.movesCaret());
        check(QuickAction.functions().contains(QuickAction.TOGGLE_PANEL));
        check(QuickAction.keyboardFunctions().contains(QuickAction.TOGGLE_PANEL));
        check(QuickAction.forSlot(3, "TOGGLE_PANEL") == QuickAction.TOGGLE_PANEL);
        System.out.println("QuickAction tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected quick-action mapping");
    }
}
