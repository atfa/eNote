package io.github.atfa.lazytype;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The one screen a daily user should ever need: five short categories of dense rows.
 * Every row shows its current state in a single summary line; tapping opens the detail
 * page, a dialog, or performs the action directly. Long explanations live in 说明 dialogs.
 */
final class SettingsHome extends SettingsPage {
    private SettingsUi.Row voiceModel, polishLevel, polishModel, target, returnState, keeper, micPerm;
    private SettingsUi.Row devTest, devPrompt;

    SettingsHome(SettingsActivity host) {
        super(host);
    }

    /** Pinned ink-jade bar: identity, version and tagline stay visible while cards scroll. */
    @Override View header() {
        LinearLayout hero = new LinearLayout(host);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackgroundResource(R.drawable.hero_bg);
        hero.setPadding(SettingsUi.dp(host, 18), SettingsUi.dp(host, 14),
                SettingsUi.dp(host, 18), SettingsUi.dp(host, 14));

        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(new BrandMark(host, true), new LinearLayout.LayoutParams(
                SettingsUi.dp(host, 38), SettingsUi.dp(host, 38)));

        LinearLayout column = new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(SettingsUi.dp(host, 13), 0, SettingsUi.dp(host, 8), 0);
        TextView title = new TextView(host);
        title.setText(R.string.ime_app_name);
        Ui.text(title, 21, host.getColor(R.color.hero_text), 1.1f);
        Ui.medium(title);
        title.setLetterSpacing(.02f);
        column.addView(title, -1, -2);
        TextView subtitle = new TextView(host);
        subtitle.setText("说话即输入 · 本地运行，不联网");
        Ui.text(subtitle, 11, host.getColor(R.color.hero_subtext), 1.2f);
        subtitle.setPadding(0, SettingsUi.dp(host, 3), 0, 0);
        column.addView(subtitle, -1, -2);
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));

        TextView version = new TextView(host);
        version.setText("v" + host.version());
        Ui.text(version, 10.5f, host.getColor(R.color.hero_text), 1f);
        Ui.medium(version);
        version.setPadding(SettingsUi.dp(host, 9), SettingsUi.dp(host, 4),
                SettingsUi.dp(host, 9), SettingsUi.dp(host, 4));
        version.setBackground(Ui.round(host, 0x1FFFFFFF, Ui.R_CHIP, 0x339BF0D4, 1));
        row.addView(version, new LinearLayout.LayoutParams(-2, -2));
        hero.addView(row, -1, -2);
        return hero;
    }

    @Override void build(LinearLayout body) {
        LinearLayout keyboard = SettingsUi.card(host, "键盘与系统", R.drawable.ic_tile_keyboard, "系统连接", body);
        SettingsUi.row(keyboard, host, "在系统设置中启用懒得敲", "")
                .view.setOnClickListener(v -> host.openSettings(Settings.ACTION_INPUT_METHOD_SETTINGS));
        SettingsUi.row(keyboard, host, "切换默认输入法", "打开系统输入法切换器")
                .view.setOnClickListener(v -> ImeSettings.manager(host).showInputMethodPicker());
        target = SettingsUi.row(keyboard, host, "回切到文字键盘", "");
        target.view.setOnClickListener(v -> host.chooseTarget());

        LinearLayout panel = SettingsUi.card(host, "输入面板", R.drawable.ic_keyboard, null, body);
        SettingsUi.switchRow(panel, host, "使用悬浮面板", "开启时用悬浮窗显示；关闭为底部面板",
                ImeSettings.floating(host), checked -> {
                    ImeSettings.setFloating(host, checked);
                    LazyIme ime = LazyIme.current();
                    if (ime != null) ime.refreshMode();
                    KeyboardReturnService service = host.lifecycleService().readyService();
                    if (service != null) service.updateOverlay();
                });
        if (Build.VERSION.SDK_INT >= 30) {
            SettingsUi.row(panel, host, "自定义面板按键", "画出面板两排：点键换功能，长按恢复默认")
                    .view.setOnClickListener(v -> host.chooseQuickSlot());
        }
        SettingsUi.row(panel, host, "自定义键盘控制键", "画出第零排：点键换功能，长按恢复默认")
                .view.setOnClickListener(v -> host.chooseKbSlots());
        SettingsUi.row(panel, host, "自定义字母键符号", "每个字母可配两个符号，长按一行恢复默认")
                .view.setOnClickListener(v -> host.chooseKeySymbols());
        SettingsUi.row(panel, host, "键盘外观与分栏", "高度、间距、底色、边框与左右分栏")
                .view.setOnClickListener(v -> host.push(new KeyboardLookPage(host)));
        SettingsUi.row(panel, host, "个人词典", "用户创造的中文名、英文产品名，新增/编辑/导入")
                .view.setOnClickListener(v -> host.push(new DictionaryPage(host)));
        SettingsUi.switchRow(panel, host, "按键震动", "输入时短振动反馈", ImeSettings.keyVibration(host),
                checked -> ImeSettings.setKeyVibration(host, checked));
        SettingsUi.switchRow(panel, host, "按键声音", "按键点击音，跟随系统音量", ImeSettings.keySound(host),
                checked -> ImeSettings.setKeySound(host, checked));

        LinearLayout repair = SettingsUi.card(host, "拼音纠错", R.drawable.ic_keyboard, "按类型开关", body);
        SettingsUi.switchRow(repair, host, "相邻换位",
                "把相邻两个字母的顺序倒回来，例如 nihoa → nihao；只尝试相邻位置，不重排整串。",
                ImeSettings.repairTranspose(host), checked -> ImeSettings.setRepairTranspose(host, checked));
        SettingsUi.switchRow(repair, host, "多打删字",
                "删掉多按的一个字母，例如 niihao → nihao、nixhao → nihao；连续重复按键会优先尝试。",
                ImeSettings.repairDelete(host), checked -> ImeSettings.setRepairDelete(host, checked));
        SettingsUi.switchRow(repair, host, "漏打补字",
                "在缺少字母的位置补一个字母，例如 niho → nihao；只在完整拼音仍可切分或原串解不通时尝试。",
                ImeSettings.repairInsert(host), checked -> ImeSettings.setRepairInsert(host, checked));
        SettingsUi.switchRow(repair, host, "邻键替换",
                "把一个字母换成键盘相邻键。解不通时如 vhang → chang；已能切分时只在该音节内换字母，如 buhaiyisi → buhaoyisi。",
                ImeSettings.repairSubstitute(host), checked -> ImeSettings.setRepairSubstitute(host, checked));
        SettingsUi.switchRow(repair, host, "两处邻键",
                "在首处邻键修好后再修后一个音节的声母，例如 vhangniang → changjiang；需同时开启邻键替换。",
                ImeSettings.repairCombined(host), checked -> ImeSettings.setRepairCombined(host, checked));
        SettingsUi.row(panel, host, "面板使用说明", "悬浮拖动、手势与两种面板模式")
                .view.setOnClickListener(v -> host.showNotes("面板使用说明",
                        "底部字母键盘的第零排有 10 个槽位，默认已放两个麦克风。把任意槽位设为麦克风即可增加或移动麦克风，设为隐藏可减少。打拼音时，第零排显示候选，空格提交首选，回车输入原字母。录音时，语音预览覆盖第零排下方的四排按键，麦克风留在原位。点按开始录音、再点写入；长按说话、松手写入、上滑取消。",
                        "悬浮面板可上下拖动：展开后按住顶部的横条上下拖（这块区域不会触发录音），收起时直接拖圆点；松手记住高度，下次展开沿用。水平位置固定，不会被拖走。",
                        "悬浮面板为圆角矩形：8 列 × 2 行，左三列、右三列上下各 6 个键，中间 2×2 是麦克风。长按麦克风说话（松手写入识别文字、上滑过取消点才取消、左右滑借用文字键盘），轻点麦克风默认输入空格（可改为开始 / 停止录音）；所有槽位都可改。"));

        LinearLayout voice = SettingsUi.card(host, "离线语音", R.drawable.ic_mic, "端侧识别", body);
        voiceModel = SettingsUi.row(voice, host, "语音模型", "");
        voiceModel.view.setOnClickListener(v -> host.push(new VoiceModelPage(host)));
        SettingsUi.switchRow(voice, host, "轻点手势", "轻点麦克风开始录音，再点写入识别文字",
                ImeSettings.tapToTalk(host), checked -> ImeSettings.setTapToTalk(host, checked));
        micPerm = SettingsUi.row(voice, host, "麦克风权限", "尚未授予，无法录音");
        micPerm.view.setOnClickListener(v -> host.requestMicPermission());

        LinearLayout polish = SettingsUi.card(host, "离线润色", R.drawable.ic_tile_polish, "实验", body);
        polishLevel = SettingsUi.row(polish, host, "润色强度", "");
        polishLevel.view.setOnClickListener(v -> host.choosePolishLevel());
        SettingsUi.row(polish, host, "三档提示词", "纠错 / 整理 / 重写各自一份，点开可改写")
                .view.setOnClickListener(v -> host.push(new PolishPromptPage(host)));
        polishModel = SettingsUi.row(polish, host, "润色模型", "");
        polishModel.view.setOnClickListener(v -> host.push(new PolishModelPage(host)));

        LinearLayout ret = SettingsUi.card(host, "回切与自动恢复", R.drawable.ic_notification, "可选", body);
        returnState = SettingsUi.row(ret, host, "回切状态", "");
        returnState.view.setOnClickListener(v -> host.push(new ReturnPage(host)));
        keeper = SettingsUi.row(ret, host, "自动恢复无障碍", "");
        keeper.view.setOnClickListener(v -> host.manageRecovery());

        LinearLayout about = SettingsUi.card(host, "关于", R.drawable.ic_settings, null, body);
        SettingsUi.row(about, host, "版本 v" + host.version(), "连点五次开启开发者选项")
                .view.setOnClickListener(v -> host.tapVersion());
        devTest = SettingsUi.row(about, host, "测试输入", "单行与多行测试（不发送）");
        devTest.view.setOnClickListener(v -> host.showTestInput());
        devPrompt = SettingsUi.row(about, host, "查看系统提示", "当前强度实际下发的润色提示词");
        devPrompt.view.setOnClickListener(v -> host.showSystemPrompt());
        SettingsUi.row(about, host, "第三方组件许可", "完全离线运行 · 许可说明见 README")
                .view.setOnClickListener(v -> host.showNotes("第三方组件许可",
                        "完全离线运行 · 第三方组件许可见 README。",
                        "语音引擎 sherpa-onnx 2.0.3（Apache-2.0）；SenseVoice-Small int8 权重由用户自行下载，商业许可不明确，请自行确认使用权。",
                        "润色引擎 MNN-LLM（阿里 MNN，Apache-2.0）；Qwen3.5-0.8B 权重由用户自行导入，商业许可不明确，请自行确认使用权。"));

        TextView credit = new TextView(host);
        credit.setText("完全离线运行 · 第三方组件许可见 README");
        Ui.text(credit, 11, host.getColor(R.color.muted), 1.4f);
        credit.setGravity(Gravity.CENTER);
        body.addView(credit, Ui.lp(-1, -2, SettingsUi.dp(host, 14)));
    }

    @Override void stateChanged(A11yLifecycle.State state, int retries) {
        if (returnState == null) return;
        returnState.setSummary(host, "自动回切：" + ReturnPage.stateText(state), ReturnPage.stateTone(state));
    }

    @Override void refresh() {
        if (voiceModel == null) return;
        boolean installed = VoiceModel.installed(host);
        voiceModel.setSummary(host, installed ? "已安装" : "未安装 · 点此下载或导入",
                installed ? R.color.ok : R.color.warn);
        polishLevel.setSummary(host, SettingsActivity.polishStrengthLabel(host), 0);
        if (PolishModel.installed(host)) {
            polishModel.setSummary(host, "已导入 · " + PolishModel.bytes(host) / (1024 * 1024) + " MB"
                    + (PolishModel.usingShared(host) ? " · 与笔记共用" : ""), R.color.ok);
        } else {
            polishModel.setSummary(host, "未导入 · 点此下载或导入", R.color.warn);
        }
        target.setSummary(host, host.targetLabel(), ImeSettings.target(host).isEmpty() ? R.color.muted : 0);
        boolean granted = host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        micPerm.view.setVisibility(granted ? View.GONE : View.VISIBLE);
        boolean dev = host.devMode();
        devTest.view.setVisibility(dev ? View.VISIBLE : View.GONE);
        devPrompt.view.setVisibility(dev ? View.VISIBLE : View.GONE);
        keeper.setSummary(host, SettingsActivity.keeperStatus(host),
                "已开启".equals(SettingsActivity.keeperStatus(host)) ? R.color.ok : 0);
    }
}