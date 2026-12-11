package io.github.atfa.lazytype;

public final class PolishGuardTest {
    private static void equal(String got, String want) {
        if (!got.equals(want)) throw new AssertionError("[" + got + "] != [" + want + "]");
    }
    private static void check(boolean value) { if (!value) throw new AssertionError(); }

    public static void main(String[] args) {
        // Fillers the model tends to keep are removed deterministically, including chained ones.
        equal(PolishGuard.clean("嗯那个我们今天下午三点开会吧"), "我们今天下午三点开会吧");
        equal(PolishGuard.clean("呃，就是说，我想问一下"), "我想问一下");
        equal(PolishGuard.clean("那个 ID 是 A123"), "ID 是 A123");
        // Text that opens with a real word is untouched.
        equal(PolishGuard.clean("那我就不去了"), "我就不去了");
        equal(PolishGuard.clean("今天天气不错"), "今天天气不错");
        // Engine leftovers never reach the editor.
        equal(PolishGuard.clean("   "), "");
        equal(PolishGuard.clean("<eop>你好"), "你好");

        equal(PolishGuard.collapse("我我我觉得可以"), "我觉得可以");
        equal(PolishGuard.collapse("这个这个文件"), "这个文件");

        equal(PolishGuard.punctuate("我们今天下午三点开会"), "我们今天下午三点开会。");
        equal(PolishGuard.punctuate("你能帮我看一下这个快递到哪了吗"), "你能帮我看一下这个快递到哪了吗？");
        equal(PolishGuard.punctuate("已经写好了。"), "已经写好了。");
        equal(PolishGuard.punctuate(""), "");

        String raw = "嗯那个我们今天下午三点开会吧然后呢把上周的报表也带上";
        check(PolishGuard.acceptable(1, raw, "我们今天下午三点开会，把上周的报表也带上。"));
        check(!PolishGuard.acceptable(1, raw, ""));
        check(!PolishGuard.acceptable(1, raw, "抱歉，我无法完成这个请求。"));
        check(!PolishGuard.acceptable(1, raw, "会议。"));
        check(!PolishGuard.acceptable(1, raw, "我们今天下午三点开会，把上周的报表也带上，并且请张三李四王五都来参加讨论。"));
        // Strong may wrap the transcript in headings and list markers; that is the point of the level.
        String items = "明天要做三件事第一把季度报表整理好第二跟客户确认交付时间第三把会议纪要发给大家";
        String markdown = "### 明日工作事项\n1. 整理季度报表\n2. 确认交付时间\n3. 发送会议纪要\n";
        check(PolishGuard.acceptable(3, items, markdown));
        check(!PolishGuard.acceptable(3, items, "抱歉，我无法完成这个请求。"));
        // The same restructure is out of bounds for the lighter levels.
        check(!PolishGuard.acceptable(1, items, markdown));
        check(!PolishGuard.acceptable(2, items, markdown + markdown + markdown));
        System.out.println("PolishGuard tests passed");
    }
}
