package io.github.atfa.lazytype;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which extra characters a letter key offers: the top-row digit plus one or two symbols.
 *
 * Every letter carries two offers, one per language mode. English keeps the single ASCII symbol it
 * always had; Chinese leads with the full-width or CJK mark and keeps the ASCII one behind it, so a
 * hold releases the mark that language actually wants. A user override replaces the Chinese offer.
 */
final class KeyChoices {
    private static final String TOP = "qwertyuiop";
    private static final String DIGITS = "1234567890";
    /** Caps lock turns the control row into these ten full-width punctuation keys. */
    static final String SHIFT_PUNCTUATION = "！＠＃￥％…＆＊（）";

    /**
     * {letter, English offer, Chinese offer}; each offer lists its symbols in order, every symbol one
     * code point. The corner glyph prints the first two.
     */
    private static final String[][] OFFERS = {
            {"Q", "%", "％%"}, {"W", "\\", "、\\"}, {"E", "|", "｜|"}, {"R", "=", "＝="},
            {"T", "[", "「["}, {"Y", "]", "」]"}, {"U", "<", "《<"}, {"I", ">", "》>"},
            {"O", "{", "【{"}, {"P", "}", "】}"},
            {"A", "@", "＠@"}, {"S", "#", "＃#"}, {"D", "$", "＄$"}, {"F", "_", "＿_"},
            {"G", "&", "＆&"}, {"H", "-", "－-"}, {"J", "+", "＋+"}, {"K", "(", "（("},
            {"L", ")", "）)"},
            {"Z", "*", "、*"}, {"X", "\"", "“”\""}, {"C", "'", "‘’'"}, {"V", ":", "：:"},
            {"B", ";", "；;"}, {"N", "!", "！!"}, {"M", "?/", "？/?"},
    };

    private static final Map<String, String[]> BY_LETTER = index(OFFERS);

    private KeyChoices() {}

    /** The number printed in the top-left corner, or null for keys outside the QWERTY top row. */
    static String digitFor(String key) {
        if (key == null || key.length() != 1) return null;
        int index = TOP.indexOf(Character.toLowerCase(key.charAt(0)));
        return index < 0 ? null : DIGITS.substring(index, index + 1);
    }

    /**
     * The symbols a key offers in the given mode, or an empty array for a key without an offer
     * (a digit-layer symbol, for instance). Chinese puts its own mark first, English never borrows.
     */
    /** 可选符号表：键盘侧（长按字母）与桥（自定义字母键符号）共用这一套。 */
    static final String[][] SYMBOLS = {
            {"，", "。", "、", "；", "：", "？", "！", "…", "—", "～", "／"},
            {"「", "」", "『", "』", "（", "）", "《", "》", "〈", "〉", "【"},
            {"】", "〔", "〕", "〖", "〗", "“", "”", "‘", "’", "·", "％"},
            {"＋", "－", "×", "÷", "＝", "≠", "≈", "≡", "±", "＜", "＞"},
            {"≤", "≥", "∞", "√", "∵", "∴", "∝", "∠", "⊥", "∥", "△"},
            {"＠", "＃", "＄", "＆", "＊", "＼", "｜", "＾", "＿", "｀", "‰"},
            {"°", "′", "″", "℃", "℉", "㎝", "㎏", "㎡", "©", "®", "™"},
            {"¥", "€", "£", "¢", "¶", "†", "‡", "※", "№", "µ", "π"},
            {"←", "→", "↑", "↓", "↔", "↕", "⇄", "⇅", "⇒", "⇐", "⇔"},
            {"①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩", "⑴"},
            {"★", "☆", "●", "○", "◆", "◇", "■", "□", "▲", "▼", "▽"},
            {"½", "¼", "¾", "⅓", "⅔", "⅛", "²", "³", "⁴", "₁", "Ω"},
            {"♪", "♫", "☺", "☹", "♥", "♡", "✓", "✗", "✚", "✱", "✳"},
    };
    static java.util.List<String> symbolCandidates(String letter) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        String[] own = symbolsFor(letter, false);
        if (own != null) java.util.Collections.addAll(out, own);
        for (String[] row : SYMBOLS) java.util.Collections.addAll(out, row);
        return new java.util.ArrayList<>(out);
    }

    static String[] symbolsFor(String key, boolean english) {
        String[] offer = BY_LETTER.get(letter(key));
        return offer == null ? new String[0] : split(english ? offer[1] : offer[2]);
    }

    /** The single character a key prints in the digit layer, or null when it has none. */
    static String symbol(String key) {
        String[] offer = BY_LETTER.get(letter(key));
        if (offer == null) return null;
        String[] ascii = split(offer[1]);
        return ascii.length == 0 ? null : ascii[0];
    }

    /**
     * What to store when the user assigns a new Chinese symbol to a key: the pick first, then the
     * rest of the built-in Chinese offer (its ASCII twin) minus the pick. An empty pick clears it.
     */
    /**
     * 把用户选的符号与内置符号合并（旧语义：只存主符号，其余自动补）。
     *
     * 这个语义让「删除内置符号」不可能：内置的两个总会被补回来。新代码路径不再用它，
     * 改由设置页直接存完整集合（见 SettingsActivity.setKeySymbols）。
     * 保留此方法仅供旧调用点过渡，新代码不要再用。
     */
    static String withPrimary(String key, String pick) {
        if (pick == null || pick.isEmpty()) return "";
        StringBuilder out = new StringBuilder(pick);
        String[] builtin = symbolsFor(key, false);
        for (String symbol : builtin) {
            if (out.indexOf(symbol) < 0 && out.length() < 3) out.append(symbol);
        }
        return out.toString();
    }

    /** The characters of one offer, split by code point; used to read back a stored override. */
    /**
     * 把存储串拆成符号列表。
     *
     * 存储格式有两种历史遗留：旧值是把符号直接连写（"、*"），新值是用空格分隔
     * （"％ % ，"）。含空格时按空格拆，否则按码点拆——否则空格会被当成一个符号，
     * 界面上表现为每两个符号之间多出一个空项。
     */
    static String[] split(String symbols) {
        if (symbols == null || symbols.isEmpty()) return new String[0];
        String trimmed = symbols.trim();
        if (trimmed.isEmpty()) return new String[0];
        if (trimmed.indexOf(' ') >= 0) {
            java.util.List<String> out = new java.util.ArrayList<>();
            for (String part : trimmed.split("\\s+")) if (!part.isEmpty()) out.add(part);
            return out.toArray(new String[0]);
        }
        String[] out = new String[trimmed.codePointCount(0, trimmed.length())];
        for (int i = 0, at = 0; at < trimmed.length(); ) {
            int size = Character.charCount(trimmed.codePointAt(at));
            out[i++] = trimmed.substring(at, at + size);
            at += size;
        }
        return out;
    }

    /**
     * Picker order: the letter, the digit (top row only), then every extra symbol, then the lower
     * case. Index 1 stays the digit when there is one, so holding and releasing still types a number.
     */
    static String[] choices(String upper, String digit, String[] symbols, String lower) {
        List<String> out = new ArrayList<>();
        out.add(upper);
        if (digit != null) out.add(digit);
        for (String symbol : symbols) out.add(symbol);
        out.add(lower);
        return out.toArray(new String[0]);
    }

    static int defaultIndex(String[] choices) {
        return Math.max(0, Math.min(1, choices.length - 1));
    }

    /** Moves the highlight with the finger; each item owns an equal horizontal slice. */
    /**
     * The bottom row's two marks follow the language the keyboard is in: English (or the digit layer)
     * gets half-width punctuation, Chinese the full-width pair. The caller decides which.
     */
    static String comma(boolean latin) { return latin ? "," : "，"; }

    static String period(boolean latin) { return latin ? "." : "。"; }

    static String[] shiftPunctuation() {
        String[] out = new String[SHIFT_PUNCTUATION.length()];
        for (int i = 0; i < out.length; i++) out[i] = SHIFT_PUNCTUATION.substring(i, i + 1);
        return out;
    }

    static int pickerIndex(float dx, float zone, int count) {
        if (count <= 0) return 0;
        int index = 1 + Math.round(dx / zone);
        return Math.max(0, Math.min(count - 1, index));
    }

    /** The row labels for the digit layer: every letter's ASCII symbol, or the letter itself. */
    static String[] labels(String[] letters) {
        String[] out = new String[letters.length];
        for (int i = 0; i < letters.length; i++) {
            String symbol = symbol(letters[i]);
            out[i] = symbol == null ? letters[i] : symbol;
        }
        return out;
    }

    private static Map<String, String[]> index(String[][] offers) {
        Map<String, String[]> map = new HashMap<>();
        for (String[] entry : offers) map.put(entry[0], entry);
        return map;
    }

    private static String letter(String key) {
        return key == null || key.isEmpty() ? "" : key.toUpperCase(Locale.ROOT);
    }
}
