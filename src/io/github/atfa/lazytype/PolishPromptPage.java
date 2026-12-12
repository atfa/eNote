package io.github.atfa.lazytype;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * The three polish prompts, editable.
 *
 * <p>The shipped wording is a measurement, not a matter of taste (docs/polish-model-study.md): the model
 * invented content until each level carried a length cap and a "start with the result" clause. Those are
 * exactly the clauses a user may want to trade away — a shorter prompt is also a faster prefill — so each
 * level keeps its own override, and clearing the field puts the shipped wording back.
 */
final class PolishPromptPage extends SettingsPage {
    private final List<SettingsUi.Row> rows = new ArrayList<>();

    PolishPromptPage(SettingsActivity host) { super(host); }

    @Override String title() { return "润色提示词"; }

    @Override void build(LinearLayout body) {
        LinearLayout card = SettingsUi.card(host, "三档提示词", R.drawable.ic_tile_polish, "点一行可改写", body);
        for (int level = 1; level <= PolishEngine.MAX; level++) {
            rows.add(SettingsUi.row(card, host, R.drawable.ic_tile_polish, PolishEngine.rulesName(level), ""));
            final int slot = level;
            rows.get(rows.size() - 1).view.setOnClickListener(v -> edit(slot));
        }
        SettingsUi.button(card, host, "三档全部恢复默认", false, () -> {
            for (int level = 1; level <= PolishEngine.MAX; level++) {
                ImeSettings.setPolishRules(host, level, "");
            }
            rebuild();
            host.broadcast();
        });

        LinearLayout notes = SettingsUi.card(host, "写法提示", R.drawable.ic_settings, null, body);
        SettingsUi.row(notes, host, R.drawable.ic_settings, "三档提示词怎么写才不会跑偏", "经验来自 docs/polish-model-study.md 的实测")
                .view.setOnClickListener(v -> host.showNotes("三档提示词怎么写才不会跑偏",
                        "模型会照抄你的措辞，含糊的「整理得更自然」等于没写：把允许改什么、不得改什么逐条列出来。",
                        "防跑偏靠两个硬约束——字数上限（例如「不超过原文的 1.2 倍」）和「第一个字就是结果本身」。"
                                + "缺了后者它会解释、复述规则，甚至把输入原样回显一遍；两条都是实测里踩过的坑。",
                        "系统提示每次都参与 prefill，越短越快：实测 100–280 ms，重写档最长。"
                                + "删掉某条约束之前，先想想是不是在拿质量换速度。"));
    }

    @Override void refresh() { rebuild(); }

    private void rebuild() {
        for (int index = 0; index < rows.size(); index++) {
            int level = index + 1;
            String edited = ImeSettings.polishRules(host, level);
            String effective = PolishEngine.rules(edited, level);
            rows.get(index).setSummary(host, summary(effective)
                    + (edited.isEmpty() ? " · 默认" : " · 已改写"), 0);
        }
    }

    private static String summary(String text) {
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= 26 ? flat : flat.substring(0, 26) + "…";
    }

    private void edit(int level) {
        String name = PolishEngine.rulesName(level);
        String shipped = PolishEngine.rules(level);
        String current = ImeSettings.polishRules(host, level);

        EditText field = new EditText(host);
        field.setHint("系统提示：告诉模型允许改什么、不许改什么");
        field.setText(current.isEmpty() ? shipped : current);
        field.setTextSize(14);
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setMinLines(6);
        field.setPadding(SettingsUi.dp(host, 14), SettingsUi.dp(host, 8),
                SettingsUi.dp(host, 14), SettingsUi.dp(host, 8));

        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(name + " · 系统提示")
                .setView(field)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .setNeutralButton("恢复默认", null)
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                ImeSettings.setPolishRules(host, level, field.getText().toString());
                rebuild();
                host.broadcast();
                dialog.dismiss();
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                ImeSettings.setPolishRules(host, level, "");
                rebuild();
                host.broadcast();
                dialog.dismiss();
            });
        });
        dialog.show();
    }
}