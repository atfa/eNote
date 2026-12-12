package io.github.atfa.lazytype;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns the single engine instance and the worker that drives it. The IME never touches MNN: it asks for a
 * rewrite and gets the answer on this worker, so a slow load or a long decode cannot block typing.
 */
final class PolishEngine {
    interface Callback { void done(String text, String stats); }

    static final int OFF = 0, LIGHT = 1, MEDIUM = 2, STRONG = 3;
    static final int MAX = STRONG;

    /**
     * 纠错: the transcript minus its speech habits. Measured failure of the first version was drift and
     * recitation — it kept fillers, and once printed the rule text itself — so the anti-drift clauses are
     * load-bearing: copy everything else verbatim, no new information, and start the answer with the result.
     * 「口头语必须删干净」是 13 条手写口述稿上的实测结论：内置版平均每例残留 0.95 个口头语，
     * 加上这一句后降到 0.35（内容保留反而从 75.1% 升到 78.6%，凭空新增从 11.6% 降到 10.3%）。
     */
    private static final String LIGHT_RULES = "你是语音转写的纠错器。口头语必须删干净，一个不留。"
            + "只允许四种改动：删口头语和语气助词"
            + "（嗯、呃、那个、就是说等句中用法，句末的语气词留着）、删重复和自我更正、补标点、"
            + "把同音错字和量词搭配改对。其余的字逐个照抄：不改措辞、不加信息、不调语序。"
            + "结果的字数不超过原文。第一个字就是结果本身，不要解释、不要复述这些规则、不要标题。";

    /**
     * 整理: sentences may move and reword, but the vocabulary stays the user's. 那句「不要补解释」
     * 是实测加上的：原来的「不得引入新的事实」被模型读成只禁数字，于是把「我倾向 B」扩成
     * 「我个人倾向方案 B，是否还有其他考量」，凭空新增 56.9%；写明禁止补解释/推论后降到 38.9%，
     * 内容保留从 41.1% 升到 53.1%。
     */
    private static final String MEDIUM_RULES = "你是语音转写的整理器。可以合并或拆分句子、调整语序、"
            + "换成更书面的说法、删口头语与重复、补标点、修同音错字。用词只能来自原文加必要的虚词，"
            + "不得引入新的事实、数字、人名或结论：不要补解释、不要补推论、不要把一句话展开成几条，"
            + "原文没说的内容一律不写。结果的字数不超过原文的 1.2 倍，句数可以比原文少。"
            + "第一个字就是结果本身，不要解释、不要复述这些规则。";

    /**
     * 重写: whole-text restructure, including a markdown list when the content enumerates. 字数上限从 1.5 倍
     * 收到 1.3 倍：实测唯一超界的那条把一句「发票开公司名还是个人名」展开成四条税务解释，
     * 长度 4.8 倍、凭空新增 92%，而收紧后 11/12 仍通过、长度比从 2.04 降到 1.64。
     */
    private static final String STRONG_RULES = "你是口述稿的重写器。把整段转写整理成结构清晰的书面稿："
            + "可调整句子和段落的顺序、改写措辞、合并或拆分句子；内容本身是并列或步骤时，"
            + "写成 markdown 列表（每项以 - 开头）。事实、数字、人名、英文一律照原文，"
            + "不新增原文没有的信息，不写开场白也不写总结。结果的字数不超过原文的 1.3 倍。"
            + "第一个字就是结果本身，不要解释、不要复述这些规则。";

    private static final String CONFIG = "{\"async\":false,\"temperature\":0.2,\"topP\":0.9,\"min_p\":0.05,"
            + "\"penalty\":1.05,\"jinja\":{\"context\":{\"enable_thinking\":false}}}";

    private static final PolishEngine INSTANCE = new PolishEngine();

    static PolishEngine get() { return INSTANCE; }

    /**
     * Off never touches the model. Strong restructures whole paragraphs, which a single-line field cannot show
     * (a list or a reordered paragraph there is just noise), so single-line editors fall back to medium while
     * the setting stays global.
     */
    static int effective(int level, boolean multiline) {
        int wanted = Math.max(OFF, Math.min(STRONG, level));
        if (wanted == OFF) return OFF;
        return multiline ? wanted : Math.min(wanted, MEDIUM);
    }

    static String rulesName(int level) {
        return level <= OFF ? "不润色" : level == STRONG ? "重写" : level == MEDIUM ? "整理" : "纠错";
    }

    static String rules(int level) {
        if (level <= OFF) return "";
        return level == STRONG ? STRONG_RULES : level == MEDIUM ? MEDIUM_RULES : LIGHT_RULES;
    }

    /**
     * What actually goes to the engine: the user's edit when they made one, the shipped wording otherwise.
     * Whitespace counts as no edit, so emptying the field in the settings dialog is the reset gesture.
     */
    static String rules(String edited, int level) {
        String trimmed = edited == null ? "" : edited.trim();
        return trimmed.isEmpty() ? rules(level) : trimmed;
    }

    private final Object lock = new Object();
    private final AtomicBoolean loading = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "polish");
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    private volatile long handle;
    private volatile boolean loaded;
    private volatile String loadReport = "";

    boolean loaded() { return loaded; }

    String loadReport() { return loadReport; }

    /** Loads once in the background; safe to call on every press, and it overlaps with speaking. */
    void prepare(File dir) {
        if (loaded || !loading.compareAndSet(false, true)) return;
        worker.execute(() -> open(dir));
    }

    /** Abandons whatever is generating; the queued job that owns it reports empty text. */
    void cancel() {
        long current = handle;
        if (current != 0) PolishNative.nativeCancel(current);
    }

    /**
     * One rewrite on the worker. {@code limit} bounds the answer, so a small unit cannot turn into a paragraph.
     * The callback runs on this worker; callers hop to the main thread before touching views or InputConnection.
     */
    void polish(String input, String rules, String previousSource, String previousPolished, int limit,
            Callback callback) {
        if (!loaded) { callback.done("", ""); return; }
        worker.execute(() -> {
            long started = System.currentTimeMillis();
            String raw;
            String stats;
            synchronized (lock) {
                if (handle == 0) { callback.done("", ""); return; }
                raw = PolishNative.nativePolish(handle, rules, previousSource, previousPolished, input, limit, null);
                stats = PolishNative.nativeStats(handle);
            }
            callback.done(raw == null ? "" : raw.trim(),
                    stats + ",\"total_ms\":" + (System.currentTimeMillis() - started));
        });
    }

    /** Releases the weights; the next press loads again. Queued on the worker so the UI never blocks on a decode. */
    void close() {
        loaded = false;
        loading.set(false);
        worker.execute(() -> {
            synchronized (lock) {
                long old = handle;
                handle = 0;
                if (old != 0) PolishNative.nativeDestroy(old);
            }
        });
    }

    private void open(File dir) {
        long started = System.currentTimeMillis();
        String report;
        // Shared note-side folders keep their export's vision-tower config verbatim; the engine
        // would ask for a visual.mnn the text-only export never ships. Patching is idempotent
        // and only writes when the file actually changes (private imports arrive pre-patched).
        PolishModel.patchModelConfig(dir);
        if (!PolishNative.load()) {
            report = "{\"error\":\"native-load-failed\"}";
        } else {
            long created = PolishNative.nativeCreate(new File(dir, "config.json").getAbsolutePath());
            if (created == 0) {
                report = "{\"error\":\"create-failed\"}";
            } else if (!PolishNative.nativeLoad(created, CONFIG)) {
                PolishNative.nativeDestroy(created);
                report = "{\"error\":\"weights-failed\"}";
            } else {
                PolishNative.nativeWarmup(created);
                synchronized (lock) {
                    handle = created;
                    loaded = true;
                }
                report = "{\"loaded_ms\":" + (System.currentTimeMillis() - started) + "}";
            }
        }
        loadReport = report;
        loading.set(false);
    }

    private PolishEngine() {}
}
