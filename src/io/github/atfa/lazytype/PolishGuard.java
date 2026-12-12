package io.github.atfa.lazytype;

import java.util.regex.Pattern;

/**
 * Deterministic half of the rewrite step. A 0.8B model reliably adds punctuation and fixes homophones but
 * keeps sentence-initial fillers and sometimes over-edits, so rules finish the job. The bounds depend on the
 * chosen strength: light keeps the wording, strong may reorder and build a list, so it is allowed to differ
 * far more from the transcript. Everything here is pure text, so it is unit-tested off-device.
 */
final class PolishGuard {
    /** Fillers that carry no meaning at the start of a clause; interior ones would need grammar, so only these. */
    private static final Pattern LEADING = Pattern.compile(
            "^\\s*(?:嗯+|呃+|啊+|哦+|唉+|那个|这个|就是说|然后呢|然后|就是|所以说|所以|那)[，,、:：\\s]*");
    /** Three or more identical characters are a stutter; two are normal Chinese (谢谢, 刚刚, 妈妈). */
    private static final Pattern REPEATED = Pattern.compile("(.)\\1{2,}");
    /** A two-character filler said twice, which no normal word looks like. */
    private static final Pattern STUTTER = Pattern.compile("(这个|那个|然后|就是|所以)\\1+");
    private static final Pattern SPACES = Pattern.compile("[ \\t]{2,}");
    private static final Pattern TERMINAL = Pattern.compile("[。！？!?；;：:，,、\\.\\s]+$");
    private static final Pattern THINK = Pattern.compile("(?s) thinking.*?</think>|^(?:好的|润色后的?正文|输出)[:：\\s]*");
    private static final String[] REFUSALS = {"抱歉", "无法", "作为一个", "作为AI", "AI 助手", "我不能"};
    /** Markdown structure only belongs to the strong level; a chat box would show the markers literally. */
    private static final Pattern MARKUP = Pattern.compile("(?m)^(?:#{1,6}|[-*+]|[0-9]+[.)]|>) ");

    /** Removes engine leftovers and leading fillers; keeps the author's words otherwise. */
    static String clean(String text) {
        if (text == null) return "";
        String value = THINK.matcher(text.replace("<eop>", "")).replaceAll("").trim();
        while (true) {
            String next = LEADING.matcher(value).replaceFirst("");
            if (next.equals(value)) break;
            value = next.trim();
        }
        return SPACES.matcher(value).replaceAll(" ").trim();
    }

    /** Collapses a stutter the recognizer produced, e.g. "我我我觉得" or "这个这个". */
    static String collapse(String text) {
        return STUTTER.matcher(REPEATED.matcher(text).replaceAll("$1")).replaceAll("$1");
    }

    /** Adds the sentence-final mark the recognizer dropped, without inventing a new sentence. */
    static String punctuate(String text) {
        String value = text.trim();
        if (value.isEmpty()) return value;
        return TERMINAL.matcher(value).replaceAll("") + (endsAsQuestion(value) ? "？" : "。");
    }

    private static boolean endsAsQuestion(String text) {
        return text.endsWith("吗") || text.endsWith("呢") || text.endsWith("么")
                || text.endsWith("吧") || text.contains("什么") || text.contains("怎么") || text.contains("为什么");
    }

    /**
     * Accepts a rewrite only when it stayed inside the bounds of the chosen strength and carries no refusal
     * boilerplate. Anything else keeps the recognizer's text, which is what the user actually said.
     */
    static boolean acceptable(int level, String raw, String polished) {
        if (polished == null) return false;
        String value = polished.trim();
        if (value.isEmpty() || raw == null || raw.isEmpty()) return false;
        for (String refusal : REFUSALS) if (value.contains(refusal)) return false;
        if (level != PolishEngine.STRONG && MARKUP.matcher(value).find()) return false;
        int before = raw.codePointCount(0, raw.length()), after = value.codePointCount(0, value.length());
        if (level == PolishEngine.STRONG) {
            // A restructure may wrap the transcript in headings and list markers, so the floor stays at 0.3.
            // 2 倍 + 40 是实测定的：48 次重写里唯一超界的那条把一句「发票开公司名还是个人名」
            // 展开成四条税务解释（4.8 倍，内容保留 47%、凭空新增 92%），其余全在 2 倍以内。
            if (after < before * 0.3 || after > before * 2 + 40 || after > 2000) return false;
            return Math.abs(sentences(raw) - sentences(value)) <= 8;
        }
        if (level == PolishEngine.MEDIUM) {
            if (after < before * 0.6 || after > before * 1.35 + 6) return false;
            return Math.abs(sentences(raw) - sentences(value)) <= 2;
        }
        // Light: wording is frozen, only fillers and repeats may go and punctuation may arrive.
        // 下界原来是「最多掉 1/4」，实测把 84 次改写里的 41 条拦掉了，而被拦的那些平均内容保留
        // 78.6%，比放行的 71.1% 还高：删口头语本来就会短一截，放到一半才与「只删不改」对齐。
        if (after < Math.max(2, before - Math.max(6, before / 2))) return false;
        if (after > before + Math.max(4, before / 10)) return false;
        return Math.abs(sentences(raw) - sentences(value)) <= 1;
    }

    /** Counts sentence ends only: a newline is list layout, not a sentence, so a Markdown list stays one sentence. */
    private static int sentences(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?') count++;
        }
        return Math.max(1, count);
    }

    private PolishGuard() {}
}
