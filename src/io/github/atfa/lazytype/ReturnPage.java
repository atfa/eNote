package io.github.atfa.lazytype;

import android.os.Build;
import android.provider.Settings;
import android.widget.LinearLayout;

/**
 * The accessibility state machine, off the home page: live return status, the system
 * accessibility entry point, and the optional Shizuku-powered auto recovery.
 */
final class ReturnPage extends SettingsPage {
    private SettingsUi.Row status, keeper;

    ReturnPage(SettingsActivity host) {
        super(host);
    }

    @Override String title() { return "回切与自动恢复"; }

    static String stateText(A11yLifecycle.State state) {
        switch (state) {
            case OFF: return "系统已关闭；请到无障碍设置开启";
            case WAIT_SYSTEM: return "系统已开启，等待系统连接";
            case UNBOUND: return "系统已开启但未连接；可在系统设置中手动关闭再打开";
            case INITIALIZING: return "服务已连接，正在初始化";
            case RETRY: return "服务初始化异常，等待本地恢复";
            case FAILED: return "本地恢复已停止；可在系统设置中手动关闭再打开";
            case READY: return "服务已连接，可自动回切";
            case UNSUPPORTED: return "此系统版本不支持";
            default: return "暂时无法确认系统授权";
        }
    }

    static int stateTone(A11yLifecycle.State state) {
        switch (state) {
            case OFF: case UNBOUND: case RETRY: return R.color.warn;
            case WAIT_SYSTEM: case INITIALIZING: return R.color.info;
            case FAILED: return R.color.danger;
            case READY: return R.color.ok;
            default: return 0;
        }
    }

    @Override void build(LinearLayout body) {
        LinearLayout card = SettingsUi.card(host, "回切服务", R.drawable.ic_notification, "可选", body);
        status = SettingsUi.row(card, host, R.drawable.ic_collapse, "自动回切", "");
        SettingsUi.Row accessibility = SettingsUi.row(card, host, R.drawable.ic_settings, "打开系统无障碍设置", "");
        accessibility.view.setEnabled(Build.VERSION.SDK_INT >= 30);
        accessibility.view.setAlpha(Build.VERSION.SDK_INT >= 30 ? 1f : .38f);
        accessibility.view.setOnClickListener(v -> host.openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        keeper = SettingsUi.row(card, host, R.drawable.ic_notification, "自动恢复无障碍", "");
        keeper.view.setOnClickListener(v -> host.manageRecovery());
        SettingsUi.row(card, host, R.drawable.ic_settings, "使用说明", "回切服务的判断方式与自动恢复的边界")
                .view.setOnClickListener(v -> host.showNotes("回切服务使用说明",
                        "回切服务是可选的。Android 11+ 才支持；窗口信号不足时请手动切回。",
                        "仅在从懒得敲横滑借用文字键盘后，通过窗口类型和状态判断键盘是否收起。不会读取输入框或窗口文字，不模拟点击，不联网。不开启也可手动切换。",
                        "自动恢复：授权后可重新开启被关闭的回切服务，或重绑连接异常的服务。系统无法区分手动关闭和自动关闭；想关闭回切时，请先关闭本功能。"));
    }

    @Override void stateChanged(A11yLifecycle.State state, int retries) {
        if (status == null) return;
        status.setSummary(host, stateText(state), stateTone(state));
    }

    @Override void refresh() {
        if (keeper == null) return;
        String current = SettingsActivity.keeperStatus(host);
        keeper.setSummary(host, current, "已开启".equals(current) ? R.color.ok : 0);
    }
}