package io.github.atfa.lazytype;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Appearance and split-screen settings. Every control applies immediately and the keyboard preview
 * pinned to the bottom of the page redraws on the same gesture, so the sliders can be judged against
 * the real geometry instead of a description.
 */
final class KeyboardLookPage extends SettingsPage {
    private static final String[] SPLIT_LABELS = {"自动", "单栏", "双栏"};
    /** Soft fills that stay legible on the dark keyboard; the first is the shipped default. */
    private static final int[] PALETTE = {
            0x24FFFFFF, 0x1A8FF0D0, 0x1A8FC4FF, 0x1AFFC98F, 0x1AC9A6FF, 0x33FFFFFF};
    private static final String[] PALETTE_LABELS = {"灰白", "玉绿", "天蓝", "暖橙", "淡紫", "浅白"};

    private KeyboardPreview preview;
    private TextView splitSummary, colourSummary;

    KeyboardLookPage(SettingsActivity host) { super(host); }

    @Override String title() { return "键盘外观与分栏"; }

    @Override void build(LinearLayout body) {
        LinearLayout splitCard = SettingsUi.card(host, "分栏", R.drawable.ic_keyboard,
                "宽屏时左右分开", body);
        SettingsUi.Row splitRow = SettingsUi.row(splitCard, host, R.drawable.ic_keyboard, "分栏方式", "");
        splitSummary = splitRow.summary;
        splitRow.view.setOnClickListener(null);
        splitRow.chevronGone();
        /* 三档分段，不再「点一下循环」：循环看不出有哪几档、当前在哪一档，
           也无法表达「这一档在你这块屏上没有意义」。
           窄屏（宽度不足 600dp）上双栏会把每个键压到无法点准，所以禁用而不是让它生效。 */
        boolean wide = wideEnoughForSplit();
        /* 窄屏上即使存过「双栏」也按单栏生效，选中项相应回落到「自动」，
           否则界面显示选中的是一个不生效的档位。 */
        int stored = ImeSettings.kbSplitMode(host);
        int shown = (!wide && stored == 2) ? 0 : stored;
        SettingsUi.segmented(splitCard, host, SPLIT_LABELS, new boolean[]{true, true, wide},
                shown, picked -> {
                    ImeSettings.setKbSplitMode(host, picked);
                    updateSummaries();
                    refreshPreview();
                });
        updateSummaries();

        LinearLayout sizeCard = SettingsUi.card(host, "尺寸", R.drawable.ic_tile_keyboard,
                "实时生效", body);
        /* 窄屏上这个滑块没有意义：留白只在宽屏生效（见 KeyboardLayout.sideMarginPx）。
           说明文字直接写明，免得用户在竖屏上调了半天看不出变化。 */
        String marginHint = wideEnoughForSplit()
                ? "键盘离屏幕左右边缘的距离，屏幕宽度的百分比"
                : "仅横屏或展开后的宽屏生效；当前竖屏宽度不足 600dp，键盘贴满宽度";
        SettingsUi.sliderRow(sizeCard, host, "左右留白", marginHint, 0, 20,
                ImeSettings.kbSideMargin(host), value -> {
                    ImeSettings.setKbSideMargin(host, value);
                    refreshPreview();
                });
        SettingsUi.sliderRow(sizeCard, host, "分栏间隙", "分栏时两半之间空出的宽度，屏幕宽度的百分比", 10, 50,
                ImeSettings.kbSplitPercent(host), value -> {
                    ImeSettings.setKbSplitPercent(host, value);
                    refreshPreview();
                });
        SettingsUi.sliderRow(sizeCard, host, "键盘高度", "每一排按键的高度（dp）", 34, 64,
                ImeSettings.kbKeyHeight(host), value -> {
                    ImeSettings.setKbKeyHeight(host, value);
                    refreshPreview();
                });
        SettingsUi.sliderRow(sizeCard, host, "键间距", "按键之间的留白（dp），点按仍覆盖缝隙", 0, 10,
                ImeSettings.kbKeyGap(host), value -> {
                    ImeSettings.setKbKeyGap(host, value);
                    refreshPreview();
                });

        LinearLayout fontCard = SettingsUi.card(host, "字号", R.drawable.ic_tile_keyboard,
                "键盘、候选词与语音预览", body);
        SettingsUi.sliderRow(fontCard, host, "键盘字号", "字母与数字键的标签大小（sp）", 14, 28,
                ImeSettings.kbFontSize(host), value -> {
                    ImeSettings.setKbFontSize(host, value);
                    refreshPreview();
                });
        SettingsUi.sliderRow(fontCard, host, "候选词字号", "候选栏文字大小（sp）", 12, 22,
                ImeSettings.kbCandidateFontSize(host), value -> {
                    ImeSettings.setKbCandidateFontSize(host, value);
                    refreshPreview();
                });
        SettingsUi.sliderRow(fontCard, host, "语音预览字号", "识别文字大小（sp）", 12, 22,
                ImeSettings.kbVoiceFontSize(host), value -> {
                    ImeSettings.setKbVoiceFontSize(host, value);
                    refreshPreview();
                });

        LinearLayout lookCard = SettingsUi.card(host, "底色与边框", R.drawable.ic_settings, null, body);
        SettingsUi.switchRow(lookCard, host, R.drawable.ic_tile_keyboard, "按键边框", "关闭后只保留底色",
                ImeSettings.kbKeyBorder(host), checked -> {
                    ImeSettings.setKbKeyBorder(host, checked);
                    refreshPreview();
                });
        SettingsUi.Row colourRow = SettingsUi.row(lookCard, host, R.drawable.ic_tile_keyboard, "按键底色", "");
        colourSummary = colourRow.summary;
        lookCard.addView(palette(), new LinearLayout.LayoutParams(-1, -2));
        updateSummaries();
    }

    @Override View footer() {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(SettingsUi.dp(host, 14), SettingsUi.dp(host, 8),
                SettingsUi.dp(host, 14), SettingsUi.dp(host, 14));
        GradientDrawable shape = Ui.round(host, 0xFF0A1517, 14, 0x1FFFFFFF, 1);
        box.setBackground(shape);

        TextView caption = new TextView(host);
        Ui.text(caption, 11.5f, 0xFF8FF0D0, 1.2f);
        Ui.medium(caption);
        caption.setText("实时预览");
        box.addView(caption, -1, -2);

        preview = new KeyboardPreview(host);
        box.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        return box;
    }

    private View palette() {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(SettingsUi.dp(host, 14), 0, SettingsUi.dp(host, 14), SettingsUi.dp(host, 10));
        for (int i = 0; i < PALETTE.length; i++) {
            final int colour = PALETTE[i];
            final String label = PALETTE_LABELS[i];
            TextView swatch = new TextView(host);
            swatch.setText(label);
            Ui.text(swatch, 11, 0xFFF2FBF8, 1f);
            swatch.setGravity(Gravity.CENTER);
            swatch.setBackground(Ui.round(host, colour, 10, 0x33FFFFFF, 1));
            swatch.setContentDescription("按键底色 " + label);
            swatch.setOnClickListener(view -> {
                ImeSettings.setKbKeyColor(host, colour);
                updateSummaries();
                refreshPreview();
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, SettingsUi.dp(host, 34), 1);
            if (i > 0) params.setMarginStart(SettingsUi.dp(host, 5));
            row.addView(swatch, params);
        }
        return row;
    }

    /** 当前屏幕是否够宽到双栏有意义。与 KeyboardLayout.split 用同一个阈值。 */
    private boolean wideEnoughForSplit() {
        android.util.DisplayMetrics metrics = host.getResources().getDisplayMetrics();
        return Math.round(metrics.widthPixels / metrics.density) >= KeyboardLayout.SPLIT_MIN_WIDTH_DP;
    }

    private void updateSummaries() {
        if (splitSummary != null) {
            int mode = ImeSettings.kbSplitMode(host);
            if (!wideEnoughForSplit() && mode == 2) mode = 0;
            String note = wideEnoughForSplit()
                    ? "自动：宽度超过 600dp 时左右分开。分栏后 G 与 V 两侧各一个。"
                    : "自动：这块屏宽度不足 600dp，始终保持单栏。双栏要等横屏或更大屏幕才有意义。";
            splitSummary.setText("当前：" + SPLIT_LABELS[mode] + "\n" + note);
            splitSummary.setVisibility(View.VISIBLE);
        }
        if (colourSummary != null) {
            colourSummary.setText("当前：" + name(ImeSettings.kbKeyColor(host)));
            colourSummary.setVisibility(View.VISIBLE);
        }
    }

    private static String name(int colour) {
        for (int i = 0; i < PALETTE.length; i++) if (PALETTE[i] == colour) return PALETTE_LABELS[i];
        return String.format(java.util.Locale.ROOT, "#%08X", colour);
    }

    private void refreshPreview() {
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
        if (preview != null) preview.reload();
    }
}
