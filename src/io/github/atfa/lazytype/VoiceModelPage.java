package io.github.atfa.lazytype;

import android.net.Uri;
import android.widget.LinearLayout;

/** Model management for the offline speech engine: status, download, import, long-form notes. */
final class VoiceModelPage extends SettingsPage {
    private SettingsUi.Row status;

    VoiceModelPage(SettingsActivity host) {
        super(host);
    }

    @Override String title() { return "语音模型"; }

    @Override void build(LinearLayout body) {
        LinearLayout card = SettingsUi.card(host, "离线语音", R.drawable.ic_mic, "端侧识别", body);
        status = SettingsUi.row(card, host, R.drawable.ic_mic, "模型状态", "");
        SettingsUi.button(card, host, "下载 / 重试语音模型", true, () -> {
            if (!VoiceModel.download(host, text -> host.runOnUiThread(() -> status.setSummary(host, text, 0)))) {
                status.setSummary(host, "下载或导入正在进行", R.color.info);
            }
        });
        SettingsUi.pair(card, host, "复制下载链接", () -> host.copyText(VoiceModel.linkText(), "语音模型下载链接已复制"),
                "从本地导入", false, () -> host.pickFolder(this, true));
        SettingsUi.row(card, host, R.drawable.ic_settings, "使用说明", "引擎、模型文件与手势的完整说明")
                .view.setOnClickListener(v -> host.showNotes("离线语音使用说明",
                        "引擎 sherpa-onnx 2.0.3（Apache-2.0），arm64；SenseVoice-Small int8 由用户自行下载，权重商业许可不明确，请自行确认使用权。约 239 MB；录音和识别不联网、不保存音频。这份模型与笔记的「离线语音」是同一份（导入或下载一次两边都生效）。单次最长 3 分钟，到上限先写入已识别的文字，可继续点按接着说；预览为离线模型周期性重算，可能延迟或变化。",
                        "在浏览器打开复制到的两条链接，下载 model.int8.onnx 与 tokens.txt（约 239 MB），放在同一文件夹，再点「从本地导入」。导入只告诉 app 模型在哪个目录，不复制第二份权重；会在本机校验 SHA-256。app 内下载的模型落在 Download/使用/SenseVoice-Small。",
                        "关闭轻点手势时轻点麦克风输入一个空格。打开后第一次轻点开始录音、松手继续说，第二次轻点写入识别文字；第二次按下后上滑过取消点仍然整段作废，不会写入。左右滑借用文字键盘两种模式都生效，长按说话也随时可用。"));
    }

    @Override void refresh() {
        if (status == null) return;
        boolean installed = VoiceModel.installed(host);
        status.setSummary(host, installed ? "已安装" : "未安装", installed ? R.color.ok : R.color.warn);
    }

    /** Import points the engine at the picked folder; the files stay where the user put them. */
    void importTree(Uri tree) {
        status.setSummary(host, "正在校验语音模型…", R.color.info);
        new Thread(() -> {
            boolean ok = VoiceModel.importTree(host, tree,
                    text -> host.runOnUiThread(() -> status.setSummary(host, text, R.color.info)));
            host.runOnUiThread(() -> {
                if (ok) {
                    status.setSummary(host, "已安装并通过校验", R.color.ok);
                    host.toast("语音模型导入完成");
                } else {
                    status.setSummary(host, "导入失败：文件缺失或校验不符，请用复制的官方链接下载", R.color.danger);
                }
            });
        }, "voice-import").start();
    }
}