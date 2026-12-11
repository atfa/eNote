package io.github.atfa.lazytype;

import android.net.Uri;
import android.widget.LinearLayout;

/** Model management for the offline polish engine: status, import, delete, long-form notes. */
final class PolishModelPage extends SettingsPage {
    private SettingsUi.Row status;

    PolishModelPage(SettingsActivity host) {
        super(host);
    }

    @Override String title() { return "润色模型"; }

    @Override void build(LinearLayout body) {
        LinearLayout card = SettingsUi.card(host, "离线润色", R.drawable.ic_tile_polish, "实验", body);
        status = SettingsUi.row(card, host, "模型状态", "");
        SettingsUi.pair(card, host, "复制下载链接", () -> host.copyText(PolishModel.linkText(), "润色模型下载链接已复制"),
                "从本地导入", true, () -> host.pickFolder(this, false));
        SettingsUi.dangerButton(card, host, "删除已导入的模型", this::delete);
        SettingsUi.row(card, host, "使用说明", "引擎、模型文件与四档强度的完整说明")
                .view.setOnClickListener(v -> host.showNotes("离线润色使用说明",
                        "MNN-LLM 引擎（阿里 MNN，Apache-2.0）+ Qwen3.5 纯文本模型，端侧 CPU 推理，关闭思考模式。完全离线：不联网、不上传、不另装应用、不启动独立服务。模型权重商业许可不明确，请自行确认使用权。模型默认与笔记的「本机模型」共用同一份权重（同一文件夹，不占双倍磁盘）；在下方「从本地导入」一个新模型时，键盘改用私有副本，笔记侧不受影响。",
                        "浏览器打开链接，下载 config.json、llm_config.json、llm.mnn、llm.mnn.weight 与分词器（tokenizer.txt 或 tokenizer.mtok），放在同一文件夹再导入；llm.mnn.json 等附属文件有就一起下。导入只认这五个文件，其余导出差异（比如权重更小的新版本）不再被拒。导入会把文件复制进应用私有目录、改写为纯文本配置，原备份不受影响。",
                        "四档强度共用一套开关：不润色（最低强度，原文直接写入、不加载模型）、轻度只删口头语、语气助词和重复，补标点、修同音错字，措辞不动；中档可改写措辞、合并或拆分句子；高档对全文梳理、可调整顺序，内容本身是并列或步骤时整理成 Markdown 列表。",
                        "档位是全局设置，但高档只在多行输入里生效——单行输入（聊天框、搜索框）会自动按中档处理，避免把列表或重排段落塞进一行。轻度/中档在说话过程中逐句润色，停止后只补最后半句；高档必须等说完拿到全文才能重排，原文仍先写入输入框。",
                        "悬浮面板的「强度切换」键按同一顺序循环：不润色 → 轻度 → 中档 → 高档 → 不润色。"));
    }

    @Override void refresh() {
        if (status == null) return;
        if (!PolishModel.installed(host)) {
            status.setSummary(host, "未导入", R.color.warn);
            return;
        }
        status.setSummary(host, "已导入 · " + PolishModel.bytes(host) / (1024 * 1024) + " MB"
                + (PolishModel.usingShared(host) ? " · 与笔记共用" : ""), R.color.ok);
    }

    /** Import copies the picked folder; the original backup is untouched. */
    void importTree(Uri tree) {
        status.setSummary(host, "正在导入…", R.color.info);
        PolishEngine.get().close();
        new Thread(() -> {
            String failure = PolishModel.importTree(host, tree,
                    (text, fraction) -> host.runOnUiThread(() -> status.setSummary(host, text, R.color.info)));
            host.runOnUiThread(() -> {
                refresh();
                if (failure == null) {
                    if (ImeSettings.polishLevel(host) == PolishEngine.OFF) {
                        ImeSettings.setPolishLevel(host, PolishEngine.LIGHT);
                    }
                    LazyIme ime = LazyIme.current();
                    if (ime != null) ime.refreshPolishState();
                    host.toast("导入完成，已启用润色");
                } else {
                    status.setSummary(host, "导入失败：" + failure, R.color.danger);
                }
                host.broadcast();
            });
        }, "polish-import").start();
    }

    private void delete() {
        if (!PolishModel.installed(host)) return;
        PolishEngine.get().close();
        PolishModel.remove(host);
        ImeSettings.setPolishLevel(host, PolishEngine.OFF);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.refreshPolishState();
        host.broadcast();
        status.setSummary(host, "已删除应用内的模型副本", R.color.muted);
    }
}