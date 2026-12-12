package io.github.atfa.lazytype;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings host: a stack of short screens instead of one endless scroll.
 *
 * The home page lists five categories as dense rows (title + one-line summary); long
 * explanations live in 说明 dialogs, model management on the voice/polish pages, and the
 * accessibility state machine on the return page. Debug-only tools (bench, prompt dump,
 * test input) hide behind a five-tap easter egg on the version row.
 *
 * Storage keys in {@link ImeSettings} are untouched: this is a pure UI reshuffle.
 */
public final class SettingsActivity extends Activity {
    static final String EXTRA_VOICE_SETUP = "io.github.atfa.lazytype.VOICE_SETUP";
    static final int REQ_POLISH_DIR = 7;
    static final int REQ_VOICE_DIR = 8;
    static final int REQ_DICTIONARY_FILE = 9;
    static final int REQ_PACKAGE_SAVE = 10;
    static final int REQ_PACKAGE_LOAD = 11;
    static final int REQ_MIC = 2;
    static final int REQ_NOTIFICATION = 1;

    private final List<SettingsPage> stack = new ArrayList<>();
    private LinearLayout headerSlot;
    private FrameLayout stage;
    private A11yLifecycle lifecycle;
    private ShizukuGrant grantAttempt;
    private SettingsPage folderPage;
    private DictionaryPage dictionaryPage;
    private int versionTaps;
    private long lastVersionTap;

    private final A11yLifecycle.Listener stateListener = (state, retries) -> {
        for (SettingsPage page : stack) page.stateChanged(state, retries);
    };

    private static int settingsNight(android.content.Context context) {
        String saved = dev.xduo.enote.Theme.loadMode(context);
        return "dark".equals(dev.xduo.enote.Theme.resolvedFor(saved, context))
                ? android.content.res.Configuration.UI_MODE_NIGHT_YES
                : android.content.res.Configuration.UI_MODE_NIGHT_NO;
    }

    @Override protected void attachBaseContext(android.content.Context base) {
        android.content.res.Configuration config = new android.content.res.Configuration(base.getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK) | settingsNight(base);
        super.attachBaseContext(base.createConfigurationContext(config));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if ((getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES) {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        }
        lifecycle = A11yLifecycle.get(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.app_bg);
        headerSlot = new LinearLayout(this);
        headerSlot.setOrientation(LinearLayout.VERTICAL);
        root.addView(headerSlot, new LinearLayout.LayoutParams(-1, -2));
        stage = new FrameLayout(this);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, 0);
                stage.setPadding(0, 0, 0, safe.bottom);
                return insets;
            });
        }
        setContentView(root);
        push(new SettingsHome(this));
        if (state == null && getIntent() != null && getIntent().getBooleanExtra(EXTRA_VOICE_SETUP, false)) {
            push(new VoiceModelPage(this));
        }
    }

    // ---------------------------------------------------------------- navigation

    void push(SettingsPage page) {
        stack.add(page);
        View view = page.view();
        stage.addView(view, new FrameLayout.LayoutParams(-1, -1));
        if (stack.size() > 1) {
            view.setTranslationX(stage.getWidth() > 0 ? stage.getWidth() : getResources().getDisplayMetrics().widthPixels);
            view.animate().translationX(0f).setDuration(180).start();
        }
        swapHeader();
        page.refresh();
    }

    void pop() {
        if (stack.size() <= 1) return;
        SettingsPage page = stack.remove(stack.size() - 1);
        View view = page.view();
        int width = stage.getWidth() > 0 ? stage.getWidth() : getResources().getDisplayMetrics().widthPixels;
        view.animate().translationX(width).setDuration(160).withEndAction(() -> {
            stage.removeView(view);
            stack.get(stack.size() - 1).refresh();
        }).start();
        swapHeader();
    }

    @Override public void onBackPressed() {
        if (stack.size() > 1) pop();
        else super.onBackPressed();
    }

    /** The home page keeps its brand hero; every other page gets a back bar. */
    private void swapHeader() {
        headerSlot.removeAllViews();
        SettingsPage top = stack.get(stack.size() - 1);
        View custom = top.header();
        if (custom != null) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.setMargins(dp(16), dp(12), dp(16), 0);
            headerSlot.addView(custom, params);
            return;
        }
        /* 顶栏对齐笔记侧设置弹层的 .phead：一颗圆形按钮（根页是关闭、子页是返回）+ 标题。
           根页原来画的是渐变 hero，与笔记侧只有一行「设置」的顶栏不是一套东西。 */
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(10), dp(16), dp(6));
        boolean root = stack.size() <= 1;
        Button back = new Button(this);
        back.setText(root ? "⌄" : "‹");
        back.setAllCaps(false);
        Ui.text(back, root ? 20 : 26, getColor(R.color.ink), 1f);
        Ui.medium(back);
        back.setMinWidth(0); back.setMinimumWidth(0);
        back.setMinimumHeight(0);
        back.setPadding(0, 0, 0, 0);
        back.setBackground(Ui.ripple(this, Ui.round(this, getColor(R.color.card), Ui.R_CHIP),
                Ui.R_CHIP, 0x140F7A63));
        back.setStateListAnimator(null);
        back.setOnClickListener(view -> { if (root) finish(); else pop(); });
        bar.addView(back, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView title = new TextView(this);
        title.setText(top.title());
        Ui.text(title, 20, getColor(R.color.ink), 1.2f);
        Ui.medium(title);
        title.setLetterSpacing(.02f);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMarginStart(dp(12));
        bar.addView(title, titleParams);
        headerSlot.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Push a refresh onto every live page (resume, focus gain, state changes). */
    void broadcast() {
        for (SettingsPage page : stack) page.refresh();
    }

    // ---------------------------------------------------------------- lifecycle

    @Override protected void onStart() {
        super.onStart();
        lifecycle.watch(stateListener);
    }

    @Override protected void onStop() {
        lifecycle.unwatch(stateListener);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        int current = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        if (current != settingsNight(this)) {
            recreate();
            return;
        }
        lifecycle.refresh();
        StrongKeeperService.ensureRunning(this);
        broadcast();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            lifecycle.refresh();
            broadcast();
        }
    }

    @Override protected void onDestroy() {
        if (grantAttempt != null) grantAttempt.cancel();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- folder imports

    /** Opens the same Download location the browser uses, so model files are one tap away. */
    void pickFolder(SettingsPage page, boolean voice) {
        folderPage = page;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            intent.putExtra("android.provider.extra.INITIAL_URI",
                    android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                            "primary:Download"));
        } catch (RuntimeException ignored) { }
        try {
            startActivityForResult(intent, voice ? REQ_VOICE_DIR : REQ_POLISH_DIR);
        } catch (RuntimeException e) {
            toast("没有可用的文件选择器");
        }
    }

    /** Opens a text file for personal-dictionary import. */
    void pickDictionaryFile(DictionaryPage page) {
        dictionaryPage = page;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_DICTIONARY_FILE);
        } catch (RuntimeException e) {
            toast("没有可用的文件选择器");
        }
    }

    /** Where to put a portable copy of everything this keyboard learned. */
    void createPackageFile() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "lazytype-user-data-" + today() + ".json");
        try {
            startActivityForResult(intent, REQ_PACKAGE_SAVE);
        } catch (RuntimeException e) {
            toast("没有可用的文件选择器");
        }
    }

    /** Restores a package exported by this or another phone. */
    void pickPackageFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PACKAGE_LOAD);
        } catch (RuntimeException e) {
            toast("没有可用的文件选择器");
        }
    }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.ROOT)
                .format(new java.util.Date());
    }

    private static String readText(android.net.Uri uri, android.content.ContentResolver resolver) {
        try (java.io.InputStream input = resolver.openInputStream(uri)) {
            if (input == null) return null;
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int read; (read = input.read(buffer)) > 0; ) bytes.write(buffer, 0, read);
            return bytes.toString("UTF-8");
        } catch (Exception error) {
            return null;
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQ_PACKAGE_SAVE || request == REQ_PACKAGE_LOAD) {
            if (result != RESULT_OK || data == null || data.getData() == null) return;
            android.net.Uri uri = data.getData();
            if (request == REQ_PACKAGE_SAVE) {
                String json = UserDataStore.collect(this);
                try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException("no stream");
                    out.write(json.getBytes("UTF-8"));
                    toast("用户数据已导出");
                } catch (Exception error) {
                    toast("无法写入该文件");
                }
                return;
            }
            String json = readText(uri, getContentResolver());
            String summary = json == null ? null : UserDataStore.apply(this, json);
            if (summary == null) {
                toast("这个文件不是有效的 LazyType 用户数据");
                return;
            }
            LazyIme running = LazyIme.current();
            if (running != null) running.reloadDictionary();
            toast(summary);
            return;
        }
        if (request == REQ_DICTIONARY_FILE) {
            DictionaryPage page = dictionaryPage;
            dictionaryPage = null;
            if (result == RESULT_OK && data != null && data.getData() != null && page != null) {
                page.importFrom(data.getData());
            }
            return;
        }
        SettingsPage page = folderPage;
        folderPage = null;
        if (result != RESULT_OK || data == null || data.getData() == null || page == null) return;
        Uri tree = data.getData();
        if (request == REQ_VOICE_DIR && page instanceof VoiceModelPage) ((VoiceModelPage) page).importTree(tree);
        if (request == REQ_POLISH_DIR && page instanceof PolishModelPage) ((PolishModelPage) page).importTree(tree);
    }

    // ---------------------------------------------------------------- shared actions

    void copyText(String text, String message) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            toast("无法访问剪贴板");
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("懒得敲", text));
        toast(message);
    }

    void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    void openSettings(String action) {
        try {
            startActivity(new Intent(action));
        } catch (android.content.ActivityNotFoundException e) {
            toast("请手动打开对应的系统设置。");
        }
    }

    void requestMicPermission() {
        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
    }

    String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    int dp(int value) { return Ui.dp(this, value); }

    A11yLifecycle lifecycleService() { return lifecycle; }

    void widen(AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window == null) return;
        window.setLayout((int) (getResources().getDisplayMetrics().widthPixels * .92f),
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** Long-form help text: the old paragraph-below-every-control, kept verbatim in a dialog. */
    void showNotes(String title, String... paragraphs) {
        StringBuilder message = new StringBuilder();
        for (String paragraph : paragraphs) {
            if (message.length() > 0) message.append("\n\n");
            message.append(paragraph);
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title)
                .setMessage(message).setPositiveButton("知道了", null).create();
        dialog.show();
        widen(dialog);
    }

    // ---------------------------------------------------------------- keyboard target

    List<InputMethodInfo> targets() {
        List<InputMethodInfo> result = new ArrayList<>();
        for (InputMethodInfo ime : ImeSettings.manager(this).getEnabledInputMethodList()) {
            if (!ImeSettings.ownId(this).equals(ime.getId())) result.add(ime);
        }
        return result;
    }

    String targetLabel() {
        String id = ImeSettings.target(this);
        String label = id.isEmpty() ? "未选择" : "已停用或不可用";
        for (InputMethodInfo ime : targets()) {
            if (id.equals(ime.getId())) label = ime.loadLabel(getPackageManager()).toString();
        }
        return label;
    }

    void chooseTarget() {
        List<InputMethodInfo> choices = targets();
        if (choices.isEmpty()) {
            toast("请先在系统设置启用一个文字键盘。");
            return;
        }
        CharSequence[] labels = new CharSequence[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            InputMethodInfo ime = choices.get(i);
            labels[i] = ime.loadLabel(getPackageManager()) + "\n" + ime.getPackageName();
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("选择已启用的文字键盘")
                .setItems(labels, (picker, index) -> {
                    KeyboardReturnService watcher = lifecycle.readyService();
                    if (watcher != null) watcher.clear("target-setting-changed");
                    ImeSettings.setTarget(this, choices.get(index).getId());
                    broadcast();
                }).setNegativeButton("取消", null).create();
        dialog.show();
        widen(dialog);
    }

    // ---------------------------------------------------------------- polish strength

    static final String[] LEVEL_LABELS = {
        "不润色 · 原文直接写入，不加载模型（最低强度）",
        "纠错 · 只删口头语、语气助词和重复，补标点、修错字，其余照抄",
        "整理 · 可合并或拆分句子、调语序、换书面说法，不引入新事实",
        "重写 · 全文梳理、调整顺序，可整理成 Markdown 列表（仅多行输入；单行自动按整理）",
    };

    void choosePolishLevel() {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("润色强度")
                .setSingleChoiceItems(LEVEL_LABELS, ImeSettings.polishLevel(this), (picker, which) -> {
                    ImeSettings.setPolishLevel(this, which);
                    if (which != PolishEngine.OFF && PolishModel.installed(this)) {
                        PolishEngine.get().prepare(PolishModel.dir(this));
                    }
                    LazyIme ime = LazyIme.current();
                    if (ime != null) ime.refreshPolishState();
                    broadcast();
                    picker.dismiss();
                })
                .setNeutralButton("强度说明", (d, which) -> showNotes("润色强度说明",
                        "四档共用一套开关：不润色（原文直接写入、不加载模型）、纠错只删口头语、语气助词和重复，补标点、修同音错字，其余的字照抄；整理可改写措辞、合并或拆分句子，但用词只能来自原文；重写对全文梳理、可调整顺序，内容本身是并列或步骤时整理成 Markdown 列表。三档的共同约束是不改原意：不得新增事实、数字与结论，字数上限分别是原文、原文的 1.2 倍、原文的 1.5 倍。",
                        "档位是全局设置，但重写只在多行输入里生效——单行输入（聊天框、搜索框）会自动按整理处理，避免把列表或重排段落塞进一行。纠错与整理在说话过程中逐句润色，停止后只补最后半句；重写必须等说完拿到全文才能重排，原文仍先写入输入框。",
                        "悬浮面板的「强度切换」键按同一顺序循环：不润色 → 纠错 → 整理 → 重写 → 不润色。"))
                .create();
        dialog.show();
        widen(dialog);
    }

    static String polishStrengthLabel(Context context) {
        int level = ImeSettings.polishLevel(context);
        boolean missing = level != PolishEngine.OFF && !PolishModel.installed(context);
        String name = level == PolishEngine.STRONG ? "重写（单行输入自动按整理）" : PolishEngine.rulesName(level);
        return name + (missing ? "（模型未导入，暂不生效）" : "");
    }

    // ---------------------------------------------------------------- panel keys

    /**
     * The floating panel's own drawing: tap a key to reassign it, hold it to restore the default.
     * This panel and the letter keyboard are configured separately (panel_slot_* vs kb_cell_*),
     * so each keeps its own layout.
     */
    void chooseQuickSlot() {
        final QuickAction[] actions = new QuickAction[QuickAction.COUNT];
        for (int i = 0; i < actions.length; i++) actions[i] = ImeSettings.quickAction(this, i);
        final PanelPreview[] preview = new PanelPreview[1];
        preview[0] = new PanelPreview(this, actions, new PanelPreview.Listener() {
            @Override public void onSlot(int slot) {
                SymbolPicker.show(SettingsActivity.this, ImeSettings.quickAction(SettingsActivity.this, slot),
                        action -> {
                            ImeSettings.setQuickAction(SettingsActivity.this, slot, action);
                            actions[slot] = action;
                            preview[0].update(actions);
                            KeyboardReturnService service = lifecycle.readyService();
                            if (service != null) service.reloadOverlayQuickActions();
                            LazyIme ime = LazyIme.current();
                            if (ime != null) ime.reloadPanel();
                        });
            }
            @Override public void onDefault(int slot) {
                actions[slot] = QuickAction.forSlot(slot, null);
                ImeSettings.setQuickAction(SettingsActivity.this, slot, actions[slot]);
                preview[0].update(actions);
                KeyboardReturnService service = lifecycle.readyService();
                if (service != null) service.reloadOverlayQuickActions();
                LazyIme ime = LazyIme.current();
                if (ime != null) ime.reloadPanel();
            }
        });

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(2), dp(6), dp(2), 0);
        page.addView(preview[0], new LinearLayout.LayoutParams(-1, -2));
        TextView hint = new TextView(this);
        hint.setText("这就是悬浮面板：点一下某个键就换它，长按恢复该键的默认。\n"
                + "「强度切换」键在关 / 轻 / 中 / 强之间循环；「切换键盘」借用你配置的文字键盘后回到这里。\n"
                + "这份配置只作用于悬浮面板，底部字母键盘的第零排另有一处配置。");
        Ui.text(hint, 12, getColor(R.color.muted), 1.45f);
        hint.setPadding(dp(2), dp(12), dp(2), 0);
        page.addView(hint, -1, -2);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("自定义按键").setView(page)
                .setPositiveButton("完成", null).create();
        dialog.show();
        widen(dialog);
    }

    /**
     * Row-0 slots of the letter keyboard, drawn as the row itself: tap a key to reassign it and the
     * drawing updates under your finger, hold a key to put that slot back on its default. The old
     * list of ten "slot N of 10" rows made you read positions instead of pointing at a key.
     */
    void chooseKbSlots() {
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(10), dp(6), dp(10), dp(6));
        final KeyboardRowPreview[] preview = new KeyboardRowPreview[1];
        preview[0] = new KeyboardRowPreview(this, new KeyboardRowPreview.Listener() {
            @Override public void onSlot(int slot) {
                SymbolPicker.showKeyboard(SettingsActivity.this, ImeSettings.kbSlot(SettingsActivity.this, slot),
                        picked -> apply(slot, picked, preview[0]));
            }
            @Override public void onDefault(int slot) {
                apply(slot, LetterKeyboard.KB_DEFAULTS[slot], preview[0]);
            }
        });
        page.addView(preview[0], new LinearLayout.LayoutParams(-1, -2));
        TextView hint = new TextView(this);
        hint.setText("这就是键盘的第零排：点一下某个键就换它，长按恢复该键的默认。\n"
                + "带 🎙 的是麦克风，可以有一个以上，每个都能长按说话、轻点开始录音。"
                + "「思考档次」键在关 / 轻 / 中 / 强之间循环，键面显示当前档位。"
                + "底部字母键盘与悬浮面板各自独立配置。");
        Ui.text(hint, 12, getColor(R.color.muted), 1.45f);
        hint.setPadding(dp(2), dp(12), dp(2), 0);
        page.addView(hint, -1, -2);
        scroll.addView(page, new android.widget.FrameLayout.LayoutParams(-1, -2));
        kbDialog = new AlertDialog.Builder(this).setTitle("自定义键盘控制键")
                .setView(scroll).setPositiveButton("完成", null).create();
        kbDialog.show();
        widen(kbDialog);
    }

    /** Stores one slot's new action, repaints the drawing and hands it to a running keyboard. */
    private void apply(int slot, QuickAction action, KeyboardRowPreview preview) {
        ImeSettings.setKbSlot(this, slot, action);
        preview.update();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadPanel();
        KeyboardReturnService service = lifecycle.readyService();
        if (service != null) service.reloadOverlayQuickActions();
    }

    private AlertDialog kbDialog;

    /**
     * Per-letter symbols: each row shows what the key offers in Chinese mode and opens the symbol
     * table to reassign it; the ASCII twin stays behind the pick, and clearing restores the default.
     */
    void chooseKeySymbols() {
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(10), dp(6), dp(10), dp(6));
        for (String key : new String[]{"Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P",
                "A", "S", "D", "F", "G", "H", "J", "K", "L", "Z", "X", "C", "V", "B", "N", "M"}) {
            final String letter = key;
            TextView rowView = new TextView(this);
            rowView.setText(letter + "　" + String.join(" ", KeyChoices.symbolsFor(letter, false)));
            Ui.text(rowView, 14, getColor(R.color.ink), 2.1f);
            rowView.setOnClickListener(view -> SymbolPicker.showKeyboard(this, null, picked -> {
                if (picked.text == null) return;
                ImeSettings.setKeySymbols(this, letter, KeyChoices.withPrimary(letter, picked.text));
                restartKeyboard();
                if (keySymbolDialog != null) keySymbolDialog.dismiss();
                chooseKeySymbols();
            }));
            rowView.setOnLongClickListener(view -> {
                ImeSettings.setKeySymbols(this, letter, null);
                restartKeyboard();
                if (keySymbolDialog != null) keySymbolDialog.dismiss();
                chooseKeySymbols();
                return true;
            });
            page.addView(rowView, new LinearLayout.LayoutParams(-1, -2));
        }
        scroll.addView(page, new android.widget.FrameLayout.LayoutParams(-1, -2));
        keySymbolDialog = new AlertDialog.Builder(this).setTitle("自定义字母键符号")
                .setMessage("长按任意一行恢复默认。")
                .setView(scroll).setPositiveButton("完成", null).create();
        keySymbolDialog.show();
        widen(keySymbolDialog);
    }

    private AlertDialog keySymbolDialog;

    /** Symbol rows are final fields of the key views, so a change needs a rebuild. */
    private void restartKeyboard() {
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    // ---------------------------------------------------------------- accessibility keeper

    static String keeperStatus(Context context) {
        return !StrongKeeperService.wanted(context) ? "已关闭"
                : !StrongKeeperService.granted(context) ? "待授权"
                : StrongKeeperService.running() ? "已开启" : "已授权，等待服务启动";
    }

    void manageRecovery() {
        if (StrongKeeperService.wanted(this)) {
            AlertDialog.Builder options = new AlertDialog.Builder(this).setTitle("自动恢复无障碍")
                    .setNegativeButton("关闭自动恢复", (dialog, which) -> stopRecovery());
            if (grantAttempt != null) options.setMessage("正在等待 Shizuku 授权");
            else if (!StrongKeeperService.granted(this)) {
                options.setMessage("尚未获得系统设置权限")
                        .setPositiveButton("重新授权", (dialog, which) -> authorizeRecovery());
            } else if (!StrongKeeperService.running()) {
                options.setMessage("系统尚未启动恢复服务")
                        .setPositiveButton("重试", (dialog, which) -> startRecovery());
            } else options.setMessage("恢复服务正在运行。想关闭系统无障碍时，请先关闭自动恢复。");
            options.show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("开启自动恢复无障碍？")
                .setMessage("授权后可重新开启被关闭的回切服务，或重绑连接异常的服务。系统无法区分手动关闭和自动关闭；想关闭回切时，请先关闭本功能。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开启", (dialog, which) -> {
                    if (StrongKeeperService.optIn(this)) authorizeRecovery();
                    broadcast();
                }).show();
    }

    private void authorizeRecovery() {
        if (StrongKeeperService.granted(this)) {
            startRecovery();
            return;
        }
        grantAttempt = new ShizukuGrant(this, (granted, hint) -> {
            grantAttempt = null;
            if (!StrongKeeperService.wanted(this) || isFinishing() || isDestroyed()) return;
            if (granted) startRecovery();
            else showAdbFallback(hint);
            broadcast();
        });
        grantAttempt.start();
    }

    private void showAdbFallback(String hint) {
        new AlertDialog.Builder(this).setTitle("使用 ADB 授权")
                .setMessage(hint + "。\n\n在已授权的 ADB 中执行以下命令。完成后返回此页面，自动恢复就会启动：\n\nadb shell pm grant "
                        + getPackageName() + " android.permission.WRITE_SECURE_SETTINGS")
                .setNegativeButton("关闭自动恢复", (dialog, which) -> stopRecovery())
                .setPositiveButton("知道了", null).show();
    }

    private void startRecovery() {
        if (StrongKeeperService.ensureRunning(this)) {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
            }
            // Foreground service startup is asynchronous.
            getWindow().getDecorView().postDelayed(this::broadcast, 500L);
        } else toast("系统未接受启动请求");
    }

    void stopRecovery() {
        if (grantAttempt != null) {
            grantAttempt.cancel();
            grantAttempt = null;
        }
        StrongKeeperService.stop(this);
        broadcast();
    }

    // ---------------------------------------------------------------- developer mode

    boolean devMode() {
        return getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("dev_mode", false);
    }

    /** Five taps on the version row within a few seconds unlocks the developer extras. */
    void tapVersion() {
        long now = System.currentTimeMillis();
        versionTaps = now - lastVersionTap > 2000 ? 1 : versionTaps + 1;
        lastVersionTap = now;
        if (devMode()) {
            new AlertDialog.Builder(this).setTitle("开发者选项")
                    .setMessage("测速、系统提示与测试输入已显示在设置里。")
                    .setNegativeButton("关闭开发者选项", (dialog, which) -> {
                        getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                                .putBoolean("dev_mode", false).apply();
                        broadcast();
                    })
                    .setPositiveButton("知道了", null).show();
            return;
        }
        if (versionTaps >= 5) {
            versionTaps = 0;
            getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                    .putBoolean("dev_mode", true).apply();
            toast("开发者选项已开启");
            broadcast();
        }
    }

    // ---------------------------------------------------------------- test input (dev)

    void showTestInput() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), 0);
        for (boolean multiline : new boolean[]{false, true}) {
            EditText edit = new EditText(this);
            edit.setHint(multiline ? "多行测试（不发送）" : "单行测试（不发送）");
            edit.setInputType(InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
            edit.setSingleLine(!multiline);
            if (multiline) edit.setMinLines(2);
            edit.setSaveEnabled(false);
            Ui.text(edit, 14, getColor(R.color.ink), 1.25f);
            edit.setHintTextColor(getColor(R.color.muted));
            edit.setBackgroundResource(R.drawable.field_bg);
            edit.setPadding(dp(14), dp(12), dp(14), dp(12));
            edit.setMinHeight(dp(48));
            box.addView(edit, Ui.lp(-1, -2, dp(10)));
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("测试输入").setView(box)
                .setPositiveButton("关闭", null).create();
        dialog.show();
        widen(dialog);
    }

    void showSystemPrompt() {
        int level = ImeSettings.polishLevel(this);
        String rules = level == PolishEngine.OFF ? "（当前为不润色，不加载模型）"
                : PolishEngine.rules(ImeSettings.polishRules(this, level), level);
        showNotes(PolishEngine.rulesName(level) + " · 实际下发的系统提示", rules);
    }
}