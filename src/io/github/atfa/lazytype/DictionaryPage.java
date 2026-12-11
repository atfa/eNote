package io.github.atfa.lazytype;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.List;

/** Manage user-created Chinese names, English/product names and imported free-form entries. */
final class DictionaryPage extends SettingsPage {
    private LinearLayout list;
    private TextView count;

    DictionaryPage(SettingsActivity host) { super(host); }

    @Override String title() { return "个人词典"; }

    @Override void build(LinearLayout body) {
        LinearLayout manage = SettingsUi.card(host, "个人词典", R.drawable.ic_settings,
                "用户自己创造的中文名、英文产品名和导入词条", body);
        count = new TextView(host);
        Ui.text(count, 12, host.getColor(R.color.muted), 1.4f);
        count.setPadding(SettingsUi.dp(host, 14), 0, SettingsUi.dp(host, 14), SettingsUi.dp(host, 8));
        manage.addView(count, -1, -2);
        SettingsUi.button(manage, host, "新增词条", true, () -> edit(null));
        SettingsUi.button(manage, host, "导入词条（粘贴/剪贴板）", false, this::importDialog);
        SettingsUi.button(manage, host, "从文件导入", false, () -> host.pickDictionaryFile(this));
        SettingsUi.button(manage, host, "复制全部（用于备份）", false,
                () -> host.copyText(dictionary().exportText(), "个人词典已复制"));
        SettingsUi.button(manage, host, "导出用户数据（打包文件）", false,
                host::createPackageFile);
        SettingsUi.button(manage, host, "从打包文件恢复（新手机）", false,
                host::pickPackageFile);
        SettingsUi.dangerButton(manage, host, "清空个人词典", () -> {
            new AlertDialog.Builder(host).setTitle("清空个人词典")
                    .setMessage("所有用户新词、英文词和导入词条都会删除，且无法撤销。")
                    .setPositiveButton("清空", (dialog, which) -> {
                        PersonalDictionaryStore.save(host, new PersonalDictionary());
                        notifyKeyboard();
                        rebuildList();
                    }).setNegativeButton("取消", null).show();
        });

        LinearLayout card = SettingsUi.card(host, "词条", R.drawable.ic_settings, null, body);
        list = new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        card.addView(list, -1, -2);
        rebuildList();
    }

    private PersonalDictionary dictionary() { return PersonalDictionaryStore.load(host); }

    private void rebuildList() {
        PersonalDictionary dictionary = dictionary();
        count.setText(dictionary.size() + " 条 · 点任意词条可编辑或删除");
        list.removeAllViews();
        List<PersonalDictionary.Entry> entries = dictionary.entries();
        entries.sort((left, right) -> Integer.compare(right.count, left.count));
        for (PersonalDictionary.Entry entry : entries) {
            TextView row = new TextView(host);
            String spellings = entry.spellings.isEmpty() ? "" : " · " + PersonalDictionary.displaySpellings(entry);
            row.setText(entry.text + "　" + entry.kind() + spellings
                    + (entry.count > 0 ? " · 使用 " + entry.count + " 次" : ""));
            Ui.text(row, 14, host.getColor(R.color.ink), 1.4f);
            row.setBackground(Ui.ripple(host,
                    Ui.round(host, host.getColor(R.color.surface_alt), 12), 12, 0x140F7A63));
            row.setPadding(SettingsUi.dp(host, 12), SettingsUi.dp(host, 10),
                    SettingsUi.dp(host, 12), SettingsUi.dp(host, 10));
            row.setOnClickListener(view -> edit(entry));
            list.addView(row, Ui.lp(-1, -2, 6));
        }
        if (entries.isEmpty()) {
            TextView empty = new TextView(host);
            empty.setText("还没有个人词条。聊天里逐字点选的名字会自动收录，也可以在这里新增或导入。");
            Ui.text(empty, 12, host.getColor(R.color.muted), 1.45f);
            empty.setPadding(SettingsUi.dp(host, 12), SettingsUi.dp(host, 6),
                    SettingsUi.dp(host, 12), SettingsUi.dp(host, 10));
            list.addView(empty, -1, -2);
        }
    }

    private EditText field(String hint, String value, int lines) {
        EditText input = new EditText(host);
        input.setHint(hint);
        input.setText(value == null ? "" : value);
        input.setTextSize(15);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setMinLines(lines);
        if (lines > 1) input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setPadding(SettingsUi.dp(host, 12), SettingsUi.dp(host, 8),
                SettingsUi.dp(host, 12), SettingsUi.dp(host, 8));
        return input;
    }

    private void edit(PersonalDictionary.Entry entry) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(SettingsUi.dp(host, 18), SettingsUi.dp(host, 6),
                SettingsUi.dp(host, 18), SettingsUi.dp(host, 2));
        TextView hint = new TextView(host);
        hint.setText("词条是最终显示的文字；拼写用空格或逗号分隔，可写多个拼音/英文拼写。");
        Ui.text(hint, 11.5f, host.getColor(R.color.muted), 1.4f);
        box.addView(hint, -1, -2);
        EditText word = field("词条，例如 张三 / ChatGPT / C++",
                entry == null ? "" : entry.text, 1);
        box.addView(word, -1, -2);
        EditText spellings = field("拼写，例如 zhangsan 或 lisi,li si / chatgpt",
                entry == null ? "" : String.join(" ", entry.spellings), 1);
        box.addView(spellings, -1, -2);
        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(entry == null ? "新增个人词" : "编辑个人词")
                .setView(box)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .setNeutralButton(entry == null ? "关闭" : "删除", null)
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String text = word.getText().toString().trim();
                List<String> keys = Arrays.asList(spellings.getText().toString().split("[,，;；\\s]+"));
                PersonalDictionary dictionary = dictionary();
                if (!dictionary.put(entry == null ? null : entry.text, text, keys, true,
                        System.currentTimeMillis())) {
                    host.toast("请填写词条和至少一个拼写");
                    return;
                }
                PersonalDictionaryStore.save(host, dictionary);
                notifyKeyboard();
                dialog.dismiss();
                rebuildList();
            });
            if (entry != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                    PersonalDictionary dictionary = dictionary();
                    dictionary.remove(entry.text);
                    PersonalDictionaryStore.save(host, dictionary);
                    notifyKeyboard();
                    dialog.dismiss();
                    rebuildList();
                });
            }
        });
        dialog.show();
    }

    private void importDialog() {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(SettingsUi.dp(host, 18), SettingsUi.dp(host, 6),
                SettingsUi.dp(host, 18), SettingsUi.dp(host, 2));
        TextView hint = new TextView(host);
        hint.setText("每行一条：词条<TAB>拼写1,拼写2。可直接粘贴从别处导出的文本；# 开头的行忽略。");
        Ui.text(hint, 11.5f, host.getColor(R.color.muted), 1.4f);
        box.addView(hint, -1, -2);
        String prefill = "";
        ClipboardManager clipboard = host.getSystemService(ClipboardManager.class);
        if (clipboard != null && clipboard.hasPrimaryClip()) {
            ClipData clip = clipboard.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence text = clip.getItemAt(0).coerceToText(host);
                if (text != null) prefill = text.toString();
            }
        }
        EditText input = field("张三<TAB>zhangsan", prefill, 6);
        ScrollView scroll = new ScrollView(host);
        scroll.addView(input, -1, -2);
        box.addView(scroll, new android.widget.LinearLayout.LayoutParams(-1, 0, 1));
        new AlertDialog.Builder(host).setTitle("导入个人词条").setView(box)
                .setPositiveButton("导入", (dialog, which) -> {
                    PersonalDictionary dictionary = dictionary();
                    int added = dictionary.importText(input.getText().toString(), System.currentTimeMillis());
                    if (added > 0) {
                        PersonalDictionaryStore.save(host, dictionary);
                        notifyKeyboard();
                        rebuildList();
                    }
                    host.toast(added > 0 ? "已导入 " + added + " 条" : "没有可导入的行，请检查格式");
                }).setNegativeButton("取消", null).show();
    }

    /** Reads a UTF-8 text file and imports every valid tab-separated line. */
    void importFrom(android.net.Uri uri) {
        String text;
        try (java.io.InputStream input = host.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IllegalArgumentException("no stream");
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int read; (read = input.read(buffer)) > 0; ) bytes.write(buffer, 0, read);
            text = bytes.toString("UTF-8");
        } catch (Exception error) {
            host.toast("无法读取该文件");
            return;
        }
        PersonalDictionary dictionary = dictionary();
        int added = dictionary.importText(text, System.currentTimeMillis());
        if (added > 0) {
            PersonalDictionaryStore.save(host, dictionary);
            notifyKeyboard();
            rebuildList();
        }
        host.toast(added > 0 ? "已导入 " + added + " 条" : "没有可导入的行，请检查格式");
    }

    private void notifyKeyboard() {
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadDictionary();
    }
}
