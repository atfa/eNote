package io.github.atfa.lazytype;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** A dense symbol table (eleven cells per row) instead of a short dropdown; any single symbol can be assigned. */
final class SymbolPicker {
    interface Pick { void on(QuickAction action); }

    private static final int COLUMNS = 11;
    private static final int FUNCTION_COLUMNS = 4;
    /** 候选符号表：KeyChoices.symbolCandidates 也读它，保证选择器与桥给的是同一套。 */
    static final String[][] SYMBOLS = {
            {"，", "。", "、", "；", "：", "？", "！", "…", "—", "～", "／"},
            {"「", "」", "『", "』", "（", "）", "《", "》", "〈", "〉", "【"},
            {"】", "〔", "〕", "〖", "〗", "“", "”", "‘", "’", "·", "％"},
            {"＋", "－", "×", "÷", "＝", "≠", "≈", "≡", "±", "＜", "＞"},
            {"≤", "≥", "∞", "√", "∵", "∴", "∝", "∠", "⊥", "∥", "△"},
            {"＠", "＃", "＄", "＆", "＊", "＼", "｜", "＾", "＿", "｀", "‰"},
            {"°", "′", "″", "℃", "℉", "㎝", "㎏", "㎡", "©", "®", "™"},
            {"¥", "€", "£", "¢", "¶", "†", "‡", "※", "№", "µ", "π"},
            {"←", "→", "↑", "↓", "↔", "↕", "⇄", "⇅", "⇒", "⇐", "⇔"},
            {"①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩", "⑴"},
            {"★", "☆", "●", "○", "◆", "◇", "■", "□", "▲", "▼", "▽"},
            {"½", "¼", "¾", "⅓", "⅔", "⅛", "²", "³", "⁴", "₁", "Ω"},
            {"♪", "♫", "☺", "☹", "♥", "♡", "✓", "✗", "✚", "✱", "✳"},
    };

    static void show(Activity host, QuickAction current, Pick pick) {
        show(host, current, QuickAction.functions(), pick);
    }

    static void showKeyboard(Activity host, QuickAction current, Pick pick) {
        show(host, current, QuickAction.keyboardFunctions(), pick);
    }

    private static void show(Activity host, QuickAction current, List<QuickAction> functions, Pick pick) {
        final AlertDialog[] holder = new AlertDialog[1];
        Pick choose = action -> {
            pick.on(action);
            if (holder[0] != null) holder[0].dismiss();
        };
        LinearLayout page = new LinearLayout(host);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(Ui.dp(host, 2), Ui.dp(host, 2), Ui.dp(host, 2), Ui.dp(host, 4));

        page.addView(current(host, current));
        page.addView(heading(host, "功能", true));
        page.addView(functionGrid(host, current, functions, choose));
        page.addView(heading(host, "符号", false));
        for (String[] row : SYMBOLS) page.addView(symbolRow(host, row, current, choose));

        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(page);
        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle("选择按键")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();
        holder[0] = dialog;
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout((int) (host.getResources().getDisplayMetrics().widthPixels * .94f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** Restates what the slot currently does, so the table always has an obvious "before". */
    private static TextView current(Context context, QuickAction current) {
        TextView view = new TextView(context);
        view.setText(current == null ? "当前按键：空" : "当前按键：" + current.label);
        Ui.text(view, 12, Ui.ink(context, R.color.muted), 1.4f);
        GradientDrawable shape = Ui.round(context, Ui.ink(context, R.color.surface_alt), 12,
                Ui.ink(context, R.color.hairline), 1);
        view.setBackground(shape);
        view.setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 12), Ui.dp(context, 8));
        return view;
    }

    private static TextView heading(Context context, String value, boolean first) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setLetterSpacing(.08f);
        view.setTextColor(Ui.ink(context, R.color.jade));
        view.setIncludeFontPadding(false);
        view.setPadding(Ui.dp(context, 2), Ui.dp(context, first ? 12 : 16), 0, Ui.dp(context, 7));
        return view;
    }

    /** Four per row: new actions (copy/paste, strength) must not squeeze every label. */
    private static View functionGrid(Context context, QuickAction current, List<QuickAction> functions, Pick choose) {
        LinearLayout grid = new LinearLayout(context);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        for (int i = 0; i < functions.size(); i++) {
            int column = i % FUNCTION_COLUMNS;
            if (column == 0) {
                row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
                rowParams.topMargin = i == 0 ? 0 : Ui.dp(context, 6);
                grid.addView(row, rowParams);
            }
            QuickAction action = functions.get(i);
            Button cell = cell(context, action.label, 12, action == current);
            cell.setOnClickListener(view -> choose.on(action));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, Ui.dp(context, 42), 1);
            if (column > 0) params.setMarginStart(Ui.dp(context, 5));
            row.addView(cell, params);
        }
        // Keep the last row's cells the same width as the rows above it.
        int filled = functions.size() % FUNCTION_COLUMNS;
        if (filled != 0 && row != null) {
            for (int i = filled; i < FUNCTION_COLUMNS; i++) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, 1, 1);
                params.setMarginStart(Ui.dp(context, 5));
                row.addView(new View(context), params);
            }
        }
        return grid;
    }

    private static LinearLayout symbolRow(Context context, String[] symbols, QuickAction current, Pick choose) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int height = Ui.dp(context, 40);
        for (int column = 0; column < COLUMNS; column++) {
            if (column > 0) row.addView(gap(context, 4));
            if (column >= symbols.length) {
                row.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1));
                continue;
            }
            String symbol = symbols[column];
            QuickAction action = QuickAction.symbol(symbol);
            Button cell = cell(context, symbol, 16, current != null && symbol.equals(current.text) && current.custom());
            cell.setOnClickListener(view -> choose.on(action));
            row.addView(cell, new LinearLayout.LayoutParams(0, height, 1));
        }
        return row;
    }

    private static Button cell(Context context, String text, int sizeSp, boolean selected) {
        Button cell = new Button(context);
        cell.setText(text);
        cell.setAllCaps(false);
        cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        cell.setMinWidth(0); cell.setMinimumWidth(0);
        cell.setMinHeight(0); cell.setMinimumHeight(0);
        cell.setPadding(0, 0, 0, 0);
        cell.setGravity(Gravity.CENTER);
        cell.setTextColor(Ui.ink(context, selected ? R.color.jade_deep : R.color.ink));
        cell.setSingleLine(true);
        cell.setEllipsize(TextUtils.TruncateAt.END);
        cell.setTypeface(Typeface.create(sizeSp <= 13 ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(Ui.dp(context, 9));
        shape.setColor(selected ? Ui.ink(context, R.color.jade_soft) : Ui.ink(context, R.color.surface));
        shape.setStroke(Math.max(1, Ui.dp(context, 1)),
                selected ? Ui.ink(context, R.color.jade) : Ui.ink(context, R.color.hairline));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(Ui.dp(context, 9));
        mask.setColor(Color.WHITE);
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(0x220F7A63), shape, mask);
        cell.setBackground(ripple);
        cell.setStateListAnimator(null);
        return cell;
    }

    private static View gap(Context context, int widthDp) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(context, widthDp), 1));
        return view;
    }
}
