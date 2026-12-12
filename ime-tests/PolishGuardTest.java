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

        // 纠错档的下界：删口头语会把句子削掉一大截，原来只许掉 1/4，实测把 84 次改写里的
        // 41 条好结果拦掉了（被拦的平均内容保留 78.6%，比放行的还高），所以放到一半。
        String spoken = "嗯那个我我觉觉得这个方案吧，就是说，风险太大了，然后，呃，最好再等等看。";
        check(PolishGuard.acceptable(1, spoken, "我觉得这个方案风险太大，最好再等等看。"));
        // 但削成半句仍然不行：保留下来的字必须还在。
        check(!PolishGuard.acceptable(1, spoken, "我觉得这个方案风险太大。"));

        // 重写档的上界收到 2 倍 + 40：实测唯一越界的那条把一句问话展开成四条税务解释。
        String question = "就是我想问一下，嗯，那个发票是开公司名还是开个人名？";
        String tax = "- 发票开具主体为“公司”还是“个人”，取决于业务场景与税务要求。\n"
                + "- 若涉及企业间交易或需抵扣进项税额的采购行为，通常由开票方使用公司名称开具发票。\n"
                + "- 若涉及自然人之间的劳务报酬或非增值税类服务交易，则可能由开票方使用个人姓名开具发票。\n"
                + "- 具体选择应依据合同条款及当地税务机关的具体规定执行。";
        check(!PolishGuard.acceptable(3, question, tax));
        check(PolishGuard.acceptable(3, question, "- 发票开公司名还是个人名？"));
        System.out.println("PolishGuard tests passed");
    }
}
