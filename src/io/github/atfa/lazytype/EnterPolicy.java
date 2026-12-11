package io.github.atfa.lazytype;

/**
 * Decides what the 回车 key means. A literal newline is the default; the editor's own action (send / search / go)
 * is used only when the editor explicitly asked for one on a single-line field.
 * IME_ACTION_UNSPECIFIED (0) is the common default in note-taking apps and must never be "performed":
 * sending it made several apps treat the press as submit and collapse the keyboard.
 */
final class EnterPolicy {
    static final int UNSPECIFIED = 0, NONE = 1;

    private EnterPolicy() { }

    static boolean preferNewline(boolean multiline, int action) {
        if (multiline) return true;
        return action == UNSPECIFIED || action == NONE;
    }

    /** The key face follows the editor: a search field says 搜索, a chat box says 发送. */
    static String label(boolean multiline, int action) {
        if (preferNewline(multiline, action)) return "↵";
        switch (action) {
            case 2: return "完成";
            case 3: return "发送";
            case 4: return "前往";
            case 5: return "下一项";
            case 6: return "完成";
            case 7: return "上一项";
            default: return "↵";
        }
    }
}
