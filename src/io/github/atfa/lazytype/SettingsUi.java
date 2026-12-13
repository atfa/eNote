package io.github.atfa.lazytype;

import android.app.Activity;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Row-and-card builders for the settings screens. The old page was one long scroll of
 * cards with paragraph-length explanations under every control; these pieces give every
 * screen the same rhythm instead: a titled card, dense rows (title plus one-line summary),
 * and long-form text moved into dialogs where it belongs.
 */
final class SettingsUi {
    interface Toggle { void on(boolean checked); }

    /** A clickable list row: title, one-line summary (可染色), optional trailing switch. */
    static final class Row {
        final LinearLayout view;
        final TextView title;
        final TextView summary;
        Switch toggle;

        Row(LinearLayout view, TextView title, TextView summary, Switch toggle) {
            this.view = view;
            this.title = title;
            this.summary = summary;
            this.toggle = toggle;
        }

        /** tone is a colours.xml semantic colour id, or 0 to fall back to muted. */
        Row setSummary(Activity activity, String text, int tone) {
            summary.setText(text);
            summary.setVisibility(text.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
            summary.setTextColor(activity.getColor(tone != 0 ? tone : R.color.muted));
            return this;
        }
    }

    private SettingsUi() {}

    static int dp(Activity activity, int value) { return Ui.dp(activity, value); }

    /** 分组标题 + 一张无头白卡，对齐笔记侧设置弹层的结构：
     *  `.pgroup`（12sp / dim2 / 700 / 字距 .5）在卡片**外面**，卡片本身只有白底、圆角 16、发线边框。
     *  原来标题画在卡片内部的头里（图标块 + 标题 + 右侧说明），那是另一种设计语言。
     *  caption 保留给少数需要「系统连接」「实验」这类右侧注记的卡片，画在分组标题右侧。 */
    static LinearLayout card(Activity activity, String title, int iconRes, String caption, LinearLayout page) {
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(activity, 2), dp(activity, 12), dp(activity, 2), dp(activity, 6));
        TextView heading = new TextView(activity);
        heading.setText(title);
        Ui.text(heading, 12f, activity.getColor(R.color.muted), 1.2f);
        Ui.medium(heading);
        heading.setLetterSpacing(.04f);
        head.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (caption != null) {
            TextView side = new TextView(activity);
            side.setText(caption);
            Ui.text(side, 11f, activity.getColor(R.color.muted), 1f);
            head.addView(side, new LinearLayout.LayoutParams(-2, -2));
        }
        page.addView(head, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.card_bg);
        box.setPadding(dp(activity, 12), dp(activity, 2), dp(activity, 12), dp(activity, 12));
        box.setElevation(dp(activity, 1));
        box.setOutlineAmbientShadowColor(0x140C1917);
        box.setOutlineSpotShadowColor(0x140C1917);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(activity, 8);
        page.addView(box, params);
        return box;
    }

    /** 一行：左侧 32dp 图标块 + 标题 14sp + 副标题 11sp + 右侧 ›，与笔记侧 .li / .mine-action 同构。
     *  iconRes 传 0 表示这一行不画图标块（少数纯文字行）。 */
    static Row row(LinearLayout box, Activity activity, int iconRes, String title, String summary) {
        LinearLayout item = rowSurface(box, activity);
        if (iconRes != 0) {
            android.widget.ImageView tile = new android.widget.ImageView(activity);
            android.graphics.drawable.Drawable icon = activity.getDrawable(iconRes);
            Ui.tint(icon, activity.getColor(R.color.jade));
            tile.setImageDrawable(icon);
            tile.setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8));
            tile.setBackground(Ui.round(activity, activity.getColor(R.color.jade_soft), 8));
            LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(dp(activity, 32), dp(activity, 32));
            tileParams.setMarginEnd(dp(activity, 10));
            item.addView(tile, tileParams);
        }
        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = new TextView(activity);
        titleView.setText(title);
        Ui.text(titleView, 14f, activity.getColor(R.color.ink), 1.3f);
        text.addView(titleView, -1, -2);
        TextView summaryView = new TextView(activity);
        Ui.text(summaryView, 11f, activity.getColor(R.color.muted), 1.35f);
        summaryView.setText(summary);
        summaryView.setPadding(0, dp(activity, 2), 0, 0);
        summaryView.setVisibility(summary.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
        text.addView(summaryView, -1, -2);
        item.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        /* 行末的 › 与笔记侧 .mine-chevron 一致：可点的行才画，switchRow 不画（开关自己就是提示）。 */
        TextView chevron = new TextView(activity);
        chevron.setText("›");
        Ui.text(chevron, 17f, activity.getColor(R.color.muted), 1f);
        chevron.setPadding(dp(activity, 8), 0, 0, 0);
        item.addView(chevron, new LinearLayout.LayoutParams(-2, -2));
        return new Row(item, titleView, summaryView, null);
    }

    /** 不带图标的旧签名：保留给纯文字行。 */
    static Row row(LinearLayout box, Activity activity, String title, String summary) {
        return row(box, activity, 0, title, summary);
    }

    /** 开关行：整行可点，开关在右，不画 ›。 */
    static Row switchRow(LinearLayout box, Activity activity, int iconRes, String title, String summary,
            boolean checked, Toggle onChange) {
        Row row = row(box, activity, iconRes, title, summary);
        /* 尺寸与配色对齐 WebView 侧 van-switch 的映射表：46×26 胶囊、22dp 正圆白点、
           开启色 acc2（青绿）。原来用系统 Switch 的默认外观——蓝色 jade、椭圆轨迹，
           两边看起来不是一套控件。 */
        Switch toggle = new Switch(activity);
        toggle.setThumbResource(R.drawable.toggle_thumb);
        toggle.setTrackResource(R.drawable.toggle_track);
        toggle.setShowText(false);
        toggle.setSwitchMinWidth(dp(activity, 46));
        toggle.setMinimumWidth(dp(activity, 46));
        toggle.setMinimumHeight(dp(activity, 26));
        toggle.setPadding(0, 0, 0, 0);
        toggle.setSplitTrack(false);
        toggle.setChecked(checked);
        toggle.setOnCheckedChangeListener((view, value) -> onChange.on(value));
        // 开关行不画 ›：开关本身就是「这里能改」的提示，两个符号并排会挤。
        row.view.removeViewAt(row.view.getChildCount() - 1);
        row.view.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
        row.view.setOnClickListener(view -> toggle.setChecked(!toggle.isChecked()));
        row.toggle = toggle;
        return row;
    }

    static Row switchRow(LinearLayout box, Activity activity, String title, String summary,
            boolean checked, Toggle onChange) {
        return switchRow(box, activity, 0, title, summary, checked, onChange);
    }

    /** A labelled slider: the value is printed on the right and applied while dragging. */
    static void sliderRow(LinearLayout box, Activity activity, String title, String summary,
            int min, int max, int value, java.util.function.IntConsumer onChange) {
        LinearLayout item = new LinearLayout(activity);
        item.setOrientation(LinearLayout.VERTICAL);
        boolean first = box.getTag() == null;
        box.setTag("rows");
        item.setBackground(first ? Ui.round(activity, 0x00000000, 0)
                                 : activity.getDrawable(R.drawable.row_hairline));
        item.setPadding(dp(activity, 2), dp(activity, 12), dp(activity, 2), dp(activity, 4));
        box.addView(item, Ui.lp(-1, -2, 0));

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = new TextView(activity);
        titleView.setText(title);
        Ui.text(titleView, 14f, activity.getColor(R.color.ink), 1.3f);
        head.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        TextView valueView = new TextView(activity);
        Ui.text(valueView, 13f, activity.getColor(R.color.jade), 1.2f);
        head.addView(valueView, -2, -2);
        item.addView(head, -1, -2);

        if (summary != null && !summary.isEmpty()) {
            TextView summaryView = new TextView(activity);
            Ui.text(summaryView, 12f, activity.getColor(R.color.muted), 1.35f);
            summaryView.setText(summary);
            summaryView.setPadding(0, dp(activity, 2), 0, 0);
            item.addView(summaryView, -1, -2);
        }

        android.widget.SeekBar bar = new android.widget.SeekBar(activity);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        valueView.setText(String.valueOf(value));
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar seekBar, int progress, boolean fromUser) {
                valueView.setText(String.valueOf(min + progress));
                if (fromUser) onChange.accept(min + progress);
            }

            @Override public void onStartTrackingTouch(android.widget.SeekBar seekBar) {}

            @Override public void onStopTrackingTouch(android.widget.SeekBar seekBar) {}
        });
        item.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    }

    /** 行：与 WebView 侧 .li 一致——平铺在同一张卡上，行与行之间一条发线，第一行不画。
     *  原来是每行一块 surface_alt 圆角块、行间留 8dp，读起来像一叠标签而不是一张列表。 */
    private static LinearLayout rowSurface(LinearLayout box, Activity activity) {
        LinearLayout item = new LinearLayout(activity);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        boolean first = box.getTag() == null;
        box.setTag("rows");
        item.setBackground(Ui.ripple(activity,
                first ? Ui.round(activity, 0x00000000, 0)
                      : activity.getDrawable(R.drawable.row_hairline), 0, 0x140F7A63));
        item.setPadding(dp(activity, 2), dp(activity, 12), dp(activity, 2), dp(activity, 12));
        box.addView(item, Ui.lp(-1, -2, 0));
        return item;
    }

    static Button button(LinearLayout box, Activity activity, String value, boolean primary, Runnable action) {
        Button button = new Button(activity);
        button.setText(value);
        button.setAllCaps(false);
        Ui.text(button, 14, primary ? activity.getColor(R.color.hero_text) : activity.getColor(R.color.jade_deep), 1f);
        Ui.medium(button);
        button.setLetterSpacing(.02f);
        button.setMinHeight(dp(activity, 46));
        button.setMinimumHeight(dp(activity, 46));
        button.setPadding(dp(activity, 16), 0, dp(activity, 16), 0);
        button.setBackgroundResource(primary ? R.drawable.btn_primary : R.drawable.btn_secondary);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        box.addView(button, Ui.lp(-1, -2, dp(activity, 8)));
        return button;
    }

    static Button dangerButton(LinearLayout box, Activity activity, String value, Runnable action) {
        Button button = new Button(activity);
        button.setText(value);
        button.setAllCaps(false);
        Ui.text(button, 14, activity.getColor(R.color.danger), 1f);
        Ui.medium(button);
        button.setMinHeight(dp(activity, 46));
        button.setMinimumHeight(dp(activity, 46));
        button.setPadding(dp(activity, 16), 0, dp(activity, 16), 0);
        button.setBackgroundResource(R.drawable.btn_danger);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        box.addView(button, Ui.lp(-1, -2, dp(activity, 8)));
        return button;
    }

    /** Two equal-width actions side by side: "copy the link" and "import what I downloaded". */
    static void pair(LinearLayout box, Activity activity, String left, Runnable leftAction,
            String right, boolean rightPrimary, Runnable rightAction) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button first = makeButton(activity, left, R.drawable.btn_secondary, activity.getColor(R.color.jade_deep), leftAction);
        Button second = makeButton(activity, right, rightPrimary ? R.drawable.btn_primary : R.drawable.btn_secondary,
                rightPrimary ? activity.getColor(R.color.hero_text) : activity.getColor(R.color.jade_deep), rightAction);
        first.setTextSize(13.5f);
        second.setTextSize(13.5f);
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(0, dp(activity, 46), 1);
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(0, dp(activity, 46), 1);
        rightParams.setMarginStart(dp(activity, 8));
        row.addView(first, leftParams);
        row.addView(second, rightParams);
        box.addView(row, Ui.lp(-1, -2, dp(activity, 8)));
    }

    private static Button makeButton(Activity activity, String value, int background, int textColor, Runnable action) {
        Button button = new Button(activity);
        button.setText(value);
        button.setAllCaps(false);
        Ui.text(button, 14, textColor, 1f);
        Ui.medium(button);
        button.setLetterSpacing(.02f);
        button.setMinHeight(dp(activity, 46));
        button.setMinimumHeight(dp(activity, 46));
        button.setPadding(dp(activity, 16), 0, dp(activity, 16), 0);
        button.setBackgroundResource(background);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        return button;
    }
}