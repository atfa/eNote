package io.github.atfa.lazytype;

import java.util.ArrayList;
import java.util.List;

/**
 * Stable persisted actions. Slots 0-5 are the top row, 6-11 the bottom row. Every slot can be remapped;
 * the default layout pairs punctuation with paste/strength and puts the keyboard switch top-left.
 * Besides the fixed presets, any single symbol can be stored as a custom action ("SYM:" + text).
 */
final class QuickAction {
    static final int COUNT = 12, TOP_COUNT = 6;
    private static final String CUSTOM = "SYM:";

    static final QuickAction COMMA = preset("COMMA", "，", "逗号 ，", "，");
    static final QuickAction PERIOD = preset("PERIOD", "。", "句号 。", "。");
    static final QuickAction QUESTION = preset("QUESTION", "？", "问号 ？", "？");
    static final QuickAction EXCLAMATION = preset("EXCLAMATION", "！", "感叹号 ！", "！");
    static final QuickAction ENUM_COMMA = preset("ENUM_COMMA", "、", "顿号 、", "、");
    static final QuickAction ENTER = preset("ENTER", "↵", "回车", null);
    static final QuickAction SPACE = preset("SPACE", "␣", "空格", " ");
    static final QuickAction DELETE = preset("DELETE", "⌫", "删除", null);
    static final QuickAction COLLAPSE = preset("COLLAPSE", "⌄", "收起键盘", null);
    /** Swaps the docked keyboard and the floating panel; {@link #labelFor} names it after the target. */
    static final QuickAction TOGGLE_PANEL = preset("TOGGLE_PANEL", "⇅", "切换悬浮", null);
    static final QuickAction SETTINGS = preset("SETTINGS", "⚙", "设置", null);
    static final QuickAction COPY = preset("COPY", "复", "复制选中文字", null);
    /** Cycles the global polish level, including 0 = off; its key paints the live level. */
    static final QuickAction STRENGTH = preset("STRENGTH", "OFF", "强度切换", null);
    static final QuickAction PASTE = preset("PASTE", "粘", "粘贴", null);
    /** Same as swiping the microphone left/right: borrow the configured text keyboard, then return. */
    static final QuickAction SWITCH_IME = preset("SWITCH_IME", "⌨", "三方键盘", null);
    /** Chinese/English toggle; its key paints the mode it will switch away from. */
    static final QuickAction LANGUAGE = preset("LANGUAGE", "ZH", "中/英切换", null);
    static final QuickAction MICROPHONE = preset("MICROPHONE", "🎙", "麦克风", null);
    /** Expands the selection: sentence, then paragraph, then the whole field. */
    static final QuickAction SELECT = preset("SELECT", "选", "选择句子/段落/全部", null);
    /** Editing shortcuts: caret keys mirror hardware arrows, the rest use the editor's own commands. */
    static final QuickAction LEFT = preset("LEFT", "←", "光标左移", null);
    static final QuickAction RIGHT = preset("RIGHT", "→", "光标右移", null);
    static final QuickAction UP = preset("UP", "↑", "光标上移", null);
    static final QuickAction DOWN = preset("DOWN", "↓", "光标下移", null);
    static final QuickAction SELECT_ALL = preset("SELECT_ALL", "全", "全选", null);
    static final QuickAction CUT = preset("CUT", "剪", "剪切选中文字", null);
    static final QuickAction UNDO = preset("UNDO", "↶", "撤销", null);
    static final QuickAction REDO = preset("REDO", "↷", "重做", null);
    static final QuickAction HIDDEN = preset("HIDDEN", "", "隐藏", null);

    /**
     * Floating voice panel defaults: the top row is the punctuation strip behind the borrow-key,
     * the bottom row is editing plus the space that commits the first candidate.
     */
    private static final QuickAction[] DEFAULTS = {
            SWITCH_IME, symbol("！"), symbol("＠"), symbol("－"), symbol("？"), DELETE,
            PASTE, STRENGTH, symbol("／"), SPACE, symbol("。"), ENTER};
    private static final QuickAction[] PRESETS = {
            COMMA, PERIOD, QUESTION, EXCLAMATION, ENUM_COMMA, SPACE, ENTER, DELETE,
            COPY, PASTE, STRENGTH, SWITCH_IME, COLLAPSE, TOGGLE_PANEL, SETTINGS, LANGUAGE, MICROPHONE, SELECT,
            LEFT, RIGHT, UP, DOWN, SELECT_ALL, CUT, UNDO, REDO, HIDDEN};
    private static final QuickAction[] FUNCTIONS = {
            SPACE, ENTER, DELETE, COPY, PASTE, STRENGTH, SWITCH_IME, TOGGLE_PANEL, LANGUAGE,
            LEFT, RIGHT, UP, DOWN, SELECT_ALL, CUT, UNDO, REDO, HIDDEN};

    final String id, glyph, label, text;

    private QuickAction(String id, String glyph, String label, String text) {
        this.id = id; this.glyph = glyph; this.label = label; this.text = text;
    }

    private static QuickAction preset(String id, String glyph, String label, String text) {
        return new QuickAction(id, glyph, label, text);
    }

    /** Symbols are one code point so a single cell stays legible. */
    static QuickAction symbol(String value) {
        if (value == null || value.isEmpty()) return HIDDEN;
        return new QuickAction(CUSTOM + value, value, "符号 " + value, value);
    }

    boolean custom() { return id.startsWith(CUSTOM); }

    /**
     * One key, two names: the docked keyboard offers 切换悬浮, the floating panel offers 切换键盘.
     * Every list and every key face states the name of the surface that key opens from there.
     */
    String labelFor(boolean floatingMode) {
        return this == TOGGLE_PANEL ? (floatingMode ? "切换键盘" : "切换悬浮") : label;
    }

    /** 0 off, 1 light, 2 medium, 3 strong — the key paints the level it is currently on. */
    /** The strength key prints two characters of the level it is on: 纠错 / 整理 / 重写, OFF when off. */
    static String strengthGlyph(int level) {
        if (level <= PolishEngine.OFF) return "OFF";
        return level >= 3 ? "重写" : level == 2 ? "整理" : "纠错";
    }

    static QuickAction forSlot(int position, String stored) {
        QuickAction decoded = decode(stored);
        if (decoded != null) return decoded;
        return position >= 0 && position < DEFAULTS.length ? DEFAULTS[position] : HIDDEN;
    }

    static QuickAction decode(String stored) {
        if (stored == null) return null;
        if (stored.startsWith(CUSTOM)) return symbol(stored.substring(CUSTOM.length()));
        for (QuickAction action : PRESETS) if (action.id.equals(stored)) return action;
        return null;
    }

    static List<QuickAction> functions() {
        List<QuickAction> result = new ArrayList<>();
        for (QuickAction action : FUNCTIONS) result.add(action);
        return result;
    }

    static List<QuickAction> keyboardFunctions() {
        List<QuickAction> result = functions();
        result.add(SELECT);
        result.add(0, MICROPHONE);
        result.add(COLLAPSE);
        result.add(SETTINGS);
        return result;
    }

    /** Enter, collapse, settings, copy and paste fire once; repeating them would spam send/hide/open/paste. */
    boolean repeats() {
        return this != HIDDEN && this != ENTER && this != COLLAPSE && this != SETTINGS
                && this != COPY && this != PASTE && this != STRENGTH && this != SWITCH_IME
                && this != TOGGLE_PANEL && this != LANGUAGE && this != MICROPHONE && this != SELECT
                && this != SELECT_ALL && this != CUT && this != UNDO && this != REDO;
    }

    boolean clipboard() { return this == COPY || this == PASTE || this == CUT; }

    /** Caret keys repeat while held; undo/redo and selection edits stay one-shot. */
    boolean movesCaret() { return this == LEFT || this == RIGHT || this == UP || this == DOWN; }

    /** Keys that type or delete text get the haptic/sound tick; pure functions stay silent. */
    boolean typesText() { return text != null || this == DELETE || this == ENTER; }

    String encode() { return id; }
}
