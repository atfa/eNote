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
    /** 直达「键盘外观与分栏」页：新设置页里那一项仍由本页承载（预览要真键盘的绘制）。 */
    static final String EXTRA_LOOK_PAGE = "io.github.atfa.lazytype.LOOK_PAGE";
    /** 直达「自动恢复无障碍」的交互流程。 */
    static final String EXTRA_RECOVERY = "io.github.atfa.lazytype.RECOVERY";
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
    private View scrim;
    private LinearLayout panel;
    private A11yLifecycle lifecycle;
    private ShizukuGrant grantAttempt;
    private SettingsPage folderPage;
    private DictionaryPage dictionaryPage;
    private int versionTaps;
    private long lastVersionTap;

    private final A11yLifecycle.Listener stateListener = (state, retries) -> {
        for (SettingsPage page : stack) page.stateChanged(state, retries);
    };

    /** 遮罩色：WebView 侧 .sheet-ovl 是 rgba(10,16,26,.42) + blur(6px)。
     *  原生侧做不到跨版本一致的背景模糊（RenderEffect 要 API 31+，且只作用于自己绘制的层），
     *  所以把不透明度提到 .58 来补那层模糊的视觉分离；API 31+ 再加真正的模糊。 */
    private static final int SCRIM_COLOR = 0x940A101A;
    /** 面板高度上限：对齐 .sheet .panel 的 max-height（88vh，留出上方一条能看到下层的边）。 */
    private static final float PANEL_HEIGHT_RATIO = .88f;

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
        /* 遮罩由我们自己画（scrim View），系统那层 dim 关掉，否则会叠成两层暗。
           windowDimAmount 不是样式属性，只能在窗口参数上设。 */
        Window window = getWindow();
        android.view.WindowManager.LayoutParams attrs = window.getAttributes();
        attrs.dimAmount = 0f;
        window.setAttributes(attrs);
        if ((getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES) {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        }
        lifecycle = A11yLifecycle.get(this);
        /* 底部抽屉外壳，对齐笔记侧弹层（WebView 的 .sheet）：
             [遮罩 scrim]  压暗整个屏幕，点一下关闭（与点遮罩关面板同一行为）
             [面板 panel]  贴底、上沿圆角 24dp、白底、发线顶边，从下往上弹入
           窗口本身是透明的（SettingsSheetTheme），所以圆角外面看到的是被遮罩压暗的下层页面。 */
        FrameLayout shell = new FrameLayout(this);
        shell.setBackgroundColor(android.graphics.Color.TRANSPARENT);

        scrim = new View(this);
        scrim.setBackgroundColor(SCRIM_COLOR);
        scrim.setOnClickListener(view -> finish());
        /* 毛玻璃只能由窗口来做：RenderEffect 只作用于自己绘制的内容，不会模糊背后那一层。
           API 31+ 的窗口模糊（FLAG_BLUR_BEHIND + setBlurBehindRadius）才是 backdrop-filter
           的对应能力；低版本没有，只靠更深的遮罩色区分层级。 */
        if (Build.VERSION.SDK_INT >= 31) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            window.setBackgroundBlurRadius(dp(6));
        }
        shell.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.sheet_panel);
        root.setElevation(dp(12));
        root.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                float radius = dp(24);
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + (int) radius, radius);
            }
        });
        root.setClipToOutline(true);
        headerSlot = new LinearLayout(this);
        headerSlot.setOrientation(LinearLayout.VERTICAL);
        root.addView(headerSlot, new LinearLayout.LayoutParams(-1, -2));
        stage = new FrameLayout(this);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, 0, safe.right, 0);
                stage.setPadding(0, 0, 0, safe.bottom);
                return insets;
            });
        }
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(-1, 0,
                android.view.Gravity.BOTTOM);
        shell.addView(root, panelParams);
        setContentView(shell);
        panel = root;
        /* 高度按屏高的 88% 收口，上方留一条能看到被压暗的下层页面（笔记侧 .panel 的 max-height:88vh）。
           布局完成后再量，屏幕高度要等窗口 attach 才准。 */
        shell.post(() -> {
            int limit = Math.round(getResources().getDisplayMetrics().heightPixels * PANEL_HEIGHT_RATIO);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) panel.getLayoutParams();
            params.height = Math.min(limit, getResources().getDisplayMetrics().heightPixels
                    - getWindow().getDecorView().getPaddingTop());
            panel.setLayoutParams(params);
            playEnter();
        });
        push(new SettingsHome(this));
        if (state == null && getIntent() != null && getIntent().getBooleanExtra(EXTRA_VOICE_SETUP, false)) {
            push(new VoiceModelPage(this));
        }
        if (state == null && getIntent() != null && getIntent().getBooleanExtra(EXTRA_LOOK_PAGE, false)) {
            push(new KeyboardLookPage(this));
        }
        if (state == null && getIntent() != null && getIntent().getBooleanExtra(EXTRA_RECOVERY, false)) {
            panel.post(this::manageRecovery);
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
        else closeSheet();
    }

    /**
     * 把手的拖拽：向上把面板拉到全屏，向下关闭。
     *
     * 状态机只有两档（88% 与 100%），拖动过程中只改高度、松手才吸附——中间高度没有意义，
     * 因为内容区是 ScrollView，面板变高只是多露出几行，不需要为此重排。
     * 判据用「位移 + 速度」：向下拖超过 96dp 或向下速度超过 900dp/s 就关；
     * 向上拖超过 48dp 或向上速度超过 600dp/s 就展开到全屏；否则回弹到原高度。
     */
    private void attachGripDrag(View grip) {
        final float[] start = new float[2];
        final int[] startHeight = new int[1];
        final boolean[] expanded = new boolean[1];
        final int[] maxHeight = new int[1];
        grip.setOnTouchListener(new View.OnTouchListener() {
            private float downY, downT;

            @Override public boolean onTouch(View view, android.view.MotionEvent event) {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downY = event.getRawY();
                        downT = event.getEventTime();
                        startHeight[0] = panel.getHeight();
                        expanded[0] = panel.getHeight() >= fullHeight() - dp(8);
                        maxHeight[0] = fullHeight();
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        float dy = event.getRawY() - downY;
                        int height = Math.round(startHeight[0] - dy);
                        int min = dp(240);
                        panel.getLayoutParams().height = Math.max(min, Math.min(maxHeight[0], height));
                        panel.requestLayout();
                        // 面板跟着手指下移一点点，给出「正在拖」的手感；超过关闭阈值时遮罩同步变淡。
                        float over = Math.max(0f, dy);
                        panel.setTranslationY(over * .35f);
                        if (over > 0) {
                            scrim.setAlpha(Math.max(.25f, 1f - over / dp(240)));
                        }
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL: {
                        float dy = event.getRawY() - downY;
                        float elapsed = Math.max(1f, event.getEventTime() - downT);
                        float velocity = dy / elapsed * 1000f;
                        panel.setTranslationY(0f);
                        scrim.setAlpha(1f);
                        /* 已展开到全屏时，向下拖是在「收回默认高度」与「关闭」之间选：
                           超过 200dp 或速度够快才关，否则先收回 88%。这样全屏状态下的
                           小幅回拖不会直接把面板关掉。 */
                        float closeAt = expanded[0] ? dp(200) : dp(96);
                        boolean close = dy > closeAt || velocity > 900f;
                        boolean expand = dy < -dp(48) || velocity < -600f;
                        if (close) { closeSheet(); return true; }
                        int target = expand ? maxHeight[0]
                                   : (expanded[0] && dy > dp(48)) ? defaultHeight()
                                   : expanded[0] ? maxHeight[0] : defaultHeight();
                        animateHeight(target);
                        return true;
                    }
                }
                return false;
            }
        });
    }

    /** 面板可长到的最大高度：整个窗口高度（全屏）。 */
    private int fullHeight() {
        return getResources().getDisplayMetrics().heightPixels;
    }

    /** 默认高度：88% 屏高，上方留一条能看到被压暗的下层页面。 */
    private int defaultHeight() {
        return Math.round(getResources().getDisplayMetrics().heightPixels * PANEL_HEIGHT_RATIO);
    }

    /** 高度吸附动画：只改 LayoutParams.height，用 ValueAnimator 驱动重排。 */
    private void animateHeight(int target) {
        final android.view.ViewGroup.LayoutParams params = panel.getLayoutParams();
        final int from = params.height;
        if (from == target) return;
        android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofInt(from, target);
        animator.setDuration(200);
        animator.setInterpolator(new android.view.animation.PathInterpolator(.2f, 1.08f, .28f, 1f));
        animator.addUpdateListener(animation -> {
            params.height = (int) animation.getAnimatedValue();
            panel.setLayoutParams(params);
        });
        animator.start();
    }

    /** 面板弹入：位移 40dp + 透明度，曲线与 .sheet .panel 的 cubic-bezier(.2,1.08,.28,1) 同族。 */
    private void playEnter() {
        float distance = dp(40);
        panel.setTranslationY(distance);
        panel.setAlpha(.5f);
        panel.animate().translationY(0f).alpha(1f)
                .setDuration(220)
                .setInterpolator(new android.view.animation.PathInterpolator(.2f, 1.08f, .28f, 1f))
                .start();
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(220).start();
    }

    /** 收场：面板下沉、遮罩淡出，动画跑完再真正结束 Activity（对齐 .sheet.closing）。 */
    private void closeSheet() {
        if (closing) return;
        closing = true;
        float distance = dp(30);
        panel.animate().translationY(distance).alpha(0f)
                .setDuration(140)
                .setInterpolator(new android.view.animation.PathInterpolator(.2f, .8f, .2f, 1f))
                .start();
        scrim.animate().alpha(0f).setDuration(140).withEndAction(this::finish).start();
    }

    private boolean closing;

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
        /* 顶栏对齐笔记侧卡片弹层的结构（.grip + .pclose）：
             ① 顶部居中的 38x4dp 把手（.grip）
             ② 一行标题，右侧一颗圆形关闭按钮（.pclose，32dp 圆、card2 底、发线边）
           根页与子页的差别只在左侧：子页多一颗返回箭头，根页没有（关闭按钮统一在右上）。
           原来根页画的是渐变 hero，子页是「‹ + 标题」，两种都不是弹层的长相。 */
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        /* 把手不只是装饰：它是一条拖拽区（上下各扩 14dp 的触控热区，细条本身按不住）。
           向上拖 → 面板长到全屏；向下拖 → 关闭面板。松手时按位移与速度决定吸附到哪一档。 */
        View gripBar = new View(this);
        gripBar.setBackground(Ui.round(this, getColor(R.color.muted), Ui.R_CHIP));
        LinearLayout gripBox = new LinearLayout(this);
        gripBox.setOrientation(LinearLayout.VERTICAL);
        gripBox.setGravity(Gravity.CENTER_HORIZONTAL);
        gripBox.setPadding(0, dp(10), 0, dp(12));
        gripBox.addView(gripBar, new LinearLayout.LayoutParams(dp(38), dp(4)));
        column.addView(gripBox, new LinearLayout.LayoutParams(-1, -2));
        attachGripDrag(gripBox);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), 0, dp(10), dp(8));
        boolean root = stack.size() <= 1;
        if (!root) {
            Button back = new Button(this);
            back.setText("‹");
            back.setAllCaps(false);
            Ui.text(back, 24, getColor(R.color.ink), 1f);
            Ui.medium(back);
            back.setMinWidth(0); back.setMinimumWidth(0);
            back.setMinimumHeight(0);
            back.setPadding(0, 0, dp(8), 0);
            back.setBackgroundResource(0);
            back.setStateListAnimator(null);
            back.setOnClickListener(view -> pop());
            bar.addView(back, new LinearLayout.LayoutParams(-2, dp(38)));
        }
        TextView title = new TextView(this);
        title.setText(top.title());
        Ui.text(title, 20, getColor(R.color.ink), 1.2f);
        Ui.medium(title);
        title.setLetterSpacing(.02f);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        Button close = new Button(this);
        close.setText("✕");
        close.setAllCaps(false);
        Ui.text(close, 13, getColor(R.color.muted), 1f);
        close.setMinWidth(0); close.setMinimumWidth(0);
        close.setMinimumHeight(0);
        close.setPadding(0, 0, 0, 0);
        close.setBackground(Ui.ripple(this, Ui.round(this, getColor(R.color.surface_alt), Ui.R_CHIP, 
                getColor(R.color.hairline), 1), Ui.R_CHIP, 0x140F7A63));
        close.setStateListAnimator(null);
        close.setOnClickListener(view -> closeSheet());
        bar.addView(close, new LinearLayout.LayoutParams(dp(32), dp(32)));
        column.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        headerSlot.addView(column, new LinearLayout.LayoutParams(-1, -2));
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

    /* ---- 键盘外观与分栏：给 Bridge 用的公开静态入口 ---- */

    /** 外观参数一次读全，JSON。键名与 setLook 的白名单一致。 */
    public static String keyboardLook(Context context) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("splitMode", ImeSettings.kbSplitMode(context));
            o.put("splitPercent", ImeSettings.kbSplitPercent(context));
            o.put("sideMargin", ImeSettings.kbSideMargin(context));
            o.put("keyHeight", ImeSettings.kbKeyHeight(context));
            o.put("keyGap", ImeSettings.kbKeyGap(context));
            o.put("fontSize", ImeSettings.kbFontSize(context));
            o.put("candidateFontSize", ImeSettings.kbCandidateFontSize(context));
            o.put("voiceFontSize", ImeSettings.kbVoiceFontSize(context));
            o.put("keyBorder", ImeSettings.kbKeyBorder(context));
            o.put("keyColor", ImeSettings.kbKeyColor(context));
        } catch (org.json.JSONException e) {
            return "{}";
        }
        return o.toString();
    }

    /**
     * 写一个外观参数，并让正在运行的键盘重建（字号与间距是视图的 final 字段，
     * 只 reload 槽位不够——旧页注释里记过这个坑）。
     * 白名单而不是反射：写错键名要变成无声失败而不是静默无操作。
     */
    public static void setKeyboardLook(Context context, String key, int value) {
        switch (key == null ? "" : key) {
            case "splitMode": ImeSettings.setKbSplitMode(context, value); break;
            case "splitPercent": ImeSettings.setKbSplitPercent(context, value); break;
            case "sideMargin": ImeSettings.setKbSideMargin(context, value); break;
            case "keyHeight": ImeSettings.setKbKeyHeight(context, value); break;
            case "keyGap": ImeSettings.setKbKeyGap(context, value); break;
            case "fontSize": ImeSettings.setKbFontSize(context, value); break;
            case "candidateFontSize": ImeSettings.setKbCandidateFontSize(context, value); break;
            case "voiceFontSize": ImeSettings.setKbVoiceFontSize(context, value); break;
            case "keyBorder": ImeSettings.setKbKeyBorder(context, value != 0); break;
            case "keyColor": ImeSettings.setKbKeyColor(context, value); break;
            default: return;
        }
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 可选底色盘（与旧页同一组 6 个），JSON 数组：[{value,label}]。 */
    public static String keyboardPalette() {
        org.json.JSONArray list = new org.json.JSONArray();
        int[] colors = {0x24FFFFFF, 0x1A8FF0D0, 0x1A8FC4FF, 0x1AFFC98F, 0x1AC9A6FF, 0x33FFFFFF};
        String[] labels = {"灰白", "玉绿", "天蓝", "暖橙", "淡紫", "浅白"};
        for (int i = 0; i < colors.length; i++) {
            org.json.JSONObject item = new org.json.JSONObject();
            try {
                item.put("value", colors[i]);
                item.put("label", labels[i]);
            } catch (org.json.JSONException e) { continue; }
            list.put(item);
        }
        return list.toString();
    }

    /* ---- 按键反馈 / 拼音纠错 / 语音 / 润色：给 Bridge 用的公开静态入口 ---- */

    /** 键盘设置页全部纯读写开关的当前值，JSON 对象。一次取回，省得每个开关一趟桥。 */
    public static String keyboardFlags(Context context) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("vibration", ImeSettings.keyVibration(context));
            o.put("sound", ImeSettings.keySound(context));
            o.put("repairTranspose", ImeSettings.repairTranspose(context));
            o.put("repairDelete", ImeSettings.repairDelete(context));
            o.put("repairInsert", ImeSettings.repairInsert(context));
            o.put("repairSubstitute", ImeSettings.repairSubstitute(context));
            o.put("repairCombined", ImeSettings.repairCombined(context));
            o.put("tapToTalk", ImeSettings.tapToTalk(context));
            o.put("polishLevel", ImeSettings.polishLevel(context));
        } catch (org.json.JSONException e) {
            return "{}";
        }
        return o.toString();
    }

    /**
     * 写一个开关。key 是 keyboardFlags 里的字段名，value 是布尔或整数（润色档位）。
     * 白名单而不是反射：反射会让「JS 传个错名字」变成静默无操作。
     */
    public static void setKeyboardFlag(Context context, String key, int value) {
        boolean on = value != 0;
        switch (key == null ? "" : key) {
            case "vibration": ImeSettings.setKeyVibration(context, on); break;
            case "sound": ImeSettings.setKeySound(context, on); break;
            case "repairTranspose": ImeSettings.setRepairTranspose(context, on); break;
            case "repairDelete": ImeSettings.setRepairDelete(context, on); break;
            case "repairInsert": ImeSettings.setRepairInsert(context, on); break;
            case "repairSubstitute": ImeSettings.setRepairSubstitute(context, on); break;
            case "repairCombined": ImeSettings.setRepairCombined(context, on); break;
            case "tapToTalk": ImeSettings.setTapToTalk(context, on); break;
            case "polishLevel": {
                ImeSettings.setPolishLevel(context, value);
                /* 档位改了要推给正在跑的键盘与悬浮窗，键面那个「强度切换」显示的是当前档。 */
                LazyIme ime = LazyIme.current();
                if (ime != null) ime.refreshPolishState();
                break;
            }
            default: break;
        }
    }

    /** 某一档润色提示词：返回 {rules: 当前生效文本, edited: 用户是否改过}。 */
    public static String polishPrompt(Context context, int level) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            String edited = ImeSettings.polishRules(context, level);
            o.put("level", level);
            o.put("edited", edited);
            o.put("shipped", PolishEngine.rules(level));
            o.put("effective", PolishEngine.rules(edited, level));
        } catch (org.json.JSONException e) {
            return "{}";
        }
        return o.toString();
    }

    /** 写某一档提示词；空串表示恢复内置措辞。 */
    public static void setPolishPrompt(Context context, int level, String rules) {
        if (level < 1 || level > PolishEngine.MAX) return;
        ImeSettings.setPolishRules(context, level, rules);
    }

    /** 三档全部恢复内置措辞。 */
    public static void resetPolishPrompts(Context context) {
        for (int level = 1; level <= PolishEngine.MAX; level++) {
            ImeSettings.setPolishRules(context, level, "");
        }
    }

    /* ---- 悬浮面板：给 Bridge 用的公开静态入口 ---- */

    /** 是否使用悬浮面板（true）还是底部面板（false）。 */
    public static boolean floatingPanel(Context context) {
        return ImeSettings.floating(context);
    }

    /**
     * 设置悬浮/底部面板，并把改动推给两个消费方：
     *   LazyIme.refreshMode()          换掉输入视图（底部键盘 ↔ 悬浮形态）
     *   KeyboardReturnService.updateOverlay()  重画悬浮窗本体（那个圆点与展开面板）
     *
     * 第二个不能省：悬浮面板的窗口由回切服务持有，不归 IME 管。只调 refreshMode 的话，
     * 设置里读到的已经是 true，但屏幕上既不会出现圆点、切到输入框也还是底部键盘
     * ——真机验收时就是这个现象。
     */
    public static void setFloatingPanel(Context context, boolean floating) {
        ImeSettings.setFloating(context, floating);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.refreshMode();
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.updateOverlay();
    }

    /**
     * 悬浮面板 12 个槽位的当前动作，JSON 数组：[{slot,id,glyph,label}]。
     * glyph 是键面显示的字符，label 是选择器里的可读名；id 用于写回。
     */
    public static String quickSlots(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (int i = 0; i < QuickAction.COUNT; i++) {
            QuickAction action = ImeSettings.quickAction(context, i);
            org.json.JSONObject item = new org.json.JSONObject();
            try {
                item.put("slot", i);
                item.put("id", action.id);
                item.put("glyph", action.glyph);
                item.put("label", action.label);
                item.put("row", i < QuickAction.TOP_COUNT ? 0 : 1);
                item.put("custom", action.custom());
            } catch (org.json.JSONException e) { continue; }
            list.put(item);
        }
        return list.toString();
    }

    /** 可选动作清单（含隐藏与自定义符号入口），JSON 数组。 */
    public static String quickChoices(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (QuickAction action : QuickAction.functions()) {
            org.json.JSONObject item = new org.json.JSONObject();
            try {
                item.put("id", action.id);
                item.put("glyph", action.glyph);
                item.put("label", action.label);
            } catch (org.json.JSONException e) { continue; }
            list.put(item);
        }
        return list.toString();
    }

    /** 给某个槽位设动作，并推给正在运行的悬浮窗与键盘。 */
    public static void setQuickSlot(Context context, int slot, String id) {
        if (slot < 0 || slot >= QuickAction.COUNT) return;
        QuickAction action = QuickAction.decode(id);
        if (action == null) return;
        ImeSettings.setQuickAction(context, slot, action);
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.reloadOverlayQuickActions();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadPanel();
    }

    /** 把某个槽位恢复成出厂默认。 */
    public static void resetQuickSlot(Context context, int slot) {
        if (slot < 0 || slot >= QuickAction.COUNT) return;
        ImeSettings.setQuickAction(context, slot, QuickAction.forSlot(slot, null));
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.reloadOverlayQuickActions();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadPanel();
    }

    /** 全部槽位恢复默认。 */
    public static void resetAllQuickSlots(Context context) {
        for (int i = 0; i < QuickAction.COUNT; i++) {
            ImeSettings.setQuickAction(context, i, QuickAction.forSlot(i, null));
        }
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.reloadOverlayQuickActions();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadPanel();
    }

    /* ---- 个人词典：给 Bridge 用的公开静态入口 ---- */

    /** 词典词条列表，JSON 数组：[{text,kind,count,spellings,manual}]，按最近使用排序。 */
    public static String dictionaryEntries(Context context) {
        io.github.atfa.lazytype.PersonalDictionary dict =
                io.github.atfa.lazytype.PersonalDictionaryStore.load(context);
        org.json.JSONArray list = new org.json.JSONArray();
        for (io.github.atfa.lazytype.PersonalDictionary.Entry entry : dict.list()) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("text", entry.text);
                o.put("kind", entry.kind());
                o.put("count", entry.count);
                o.put("manual", entry.manual);
                o.put("spellings", new org.json.JSONArray(entry.spellings));
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 新增或改写一条词条（text 为显示文字，spellings 为空格分隔的拼音/拼写）。 */
    public static void dictionaryPut(Context context, String text, String spellings) {
        if (text == null || text.trim().isEmpty()) return;
        io.github.atfa.lazytype.PersonalDictionary dict =
                io.github.atfa.lazytype.PersonalDictionaryStore.load(context);
        long now = System.currentTimeMillis();
        String clean = text.trim();
        dict.remove(clean);
        String[] parts = spellings == null ? new String[0] : spellings.trim().split("\\s+");
        boolean any = false;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            dict.learn(part, clean, now);
            any = true;
        }
        if (!any) dict.learn(clean, clean, now);
        io.github.atfa.lazytype.PersonalDictionaryStore.save(context, dict);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 删除一条词条。 */
    public static void dictionaryDelete(Context context, String text) {
        if (text == null) return;
        io.github.atfa.lazytype.PersonalDictionary dict =
                io.github.atfa.lazytype.PersonalDictionaryStore.load(context);
        /* 先取拼写再删：学习路径同时写了旧表（sime_phrases / sime_english），
           只删新表的话旧表那条还在，输入时照样出现。 */
        java.util.List<String> spellings = dict.forget(text);
        android.util.Log.i("enote", "dictionaryDelete text=" + text
                + " spellings=" + spellings + " size=" + dict.size());
        io.github.atfa.lazytype.PersonalDictionaryStore.save(context, dict);
        io.github.atfa.lazytype.Composition.forgetWord(context, text, spellings);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 清空全部词条。 */
    public static void dictionaryClear(Context context) {
        /* 旧学习表是另一套存储，清空词典时必须一起清，否则候选里还会冒出来。 */
        context.getSharedPreferences("sime_phrases", Context.MODE_PRIVATE).edit().clear().apply();
        context.getSharedPreferences("sime_english", Context.MODE_PRIVATE).edit().clear().apply();
        io.github.atfa.lazytype.PersonalDictionaryStore.save(context,
                new io.github.atfa.lazytype.PersonalDictionary());
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 清除全部英文学习记录（sime_english）与中文学习记录（sime_phrases），保留个人词典。 */
    public static void clearLearnedWords(Context context) {
        context.getSharedPreferences("sime_english", Context.MODE_PRIVATE).edit().clear().apply();
        context.getSharedPreferences("sime_phrases", Context.MODE_PRIVATE).edit().clear().apply();
        io.github.atfa.lazytype.PersonalDictionaryStore.touch();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 润色模型当前是否用的是笔记侧那份（共用时不允许删除）。 */
    public static boolean polishModelShared(Context context) {
        return io.github.atfa.lazytype.PolishModel.usingShared(context);
    }

    /** 润色模型占用字节数。 */
    public static long polishModelBytes(Context context) {
        return io.github.atfa.lazytype.PolishModel.bytes(context);
    }

    /** 删除应用内的润色模型私有副本；共用笔记侧那份时不动。 */
    public static boolean removePolishModel(Context context) {
        if (io.github.atfa.lazytype.PolishModel.usingShared(context)) return false;
        io.github.atfa.lazytype.PolishModel.remove(context);
        return true;
    }

    /* ---- 第零排与字母键符号：给 Bridge 用的公开静态入口 ---- */

    /** 第零排 10 个槽位，JSON：[{slot,glyph,label,id,custom}]。 */
    public static String keyboardRow0(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (int slot = 0; slot < LetterKeyboard.KB_SLOTS; slot++) {
            QuickAction action = ImeSettings.kbSlot(context, slot);
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("slot", slot);
                o.put("id", action.encode());
                o.put("glyph", action.glyph);
                o.put("label", action.label);
                o.put("custom", ImeSettings.kbSlotCustom(context, slot));
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 第零排可换的动作清单，JSON：[{id,glyph,label}]。 */
    public static String keyboardRow0Choices(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (QuickAction action : QuickAction.keyboardFunctions()) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("id", action.encode());
                o.put("glyph", action.glyph);
                o.put("label", action.label);
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 把某一格换成指定动作。 */
    public static void setKeyboardRow0(Context context, int slot, String id) {
        QuickAction action = QuickAction.decode(id);
        ImeSettings.setKbSlot(context, slot, action);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 恢复某一格的默认。 */
    public static void resetKeyboardRow0(Context context, int slot) {
        if (slot < 0 || slot >= LetterKeyboard.KB_SLOTS) return;
        ImeSettings.setKbSlot(context, slot, LetterKeyboard.KB_DEFAULTS[slot]);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 26 个字母各自的符号，JSON：[{letter,symbols:[...]}]。 */
    public static String keySymbols(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (String letter : "QWERTYUIOPASDFGHJKLZXCVBNM".split("")) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("letter", letter);
                /* 用户覆盖优先：ImeSettings.keySymbols 存的是自定义串，null 表示用内置。
                   之前这里只读 KeyChoices.symbolsFor（内置表），改完设置读回来还是旧值，
                   表现为「改了不生效」。与 LetterKeyboard.symbolsNow 的取值顺序保持一致。 */
                String custom = ImeSettings.keySymbols(context, letter);
                String[] symbols = custom != null
                        ? KeyChoices.split(custom) : KeyChoices.symbolsFor(letter, false);
                o.put("symbols", new org.json.JSONArray(symbols));
                /* custom == null 才算「没设过」。存了空串是「用户删光了」，也算自定义。 */
                o.put("custom", custom != null);
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 某一字母可选的符号清单（与旧页 SymbolPicker 同一套候选）。 */
    public static String symbolChoices(Context context, String letter) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (String s : KeyChoices.symbolCandidates(letter)) {
            list.put(s);
        }
        return list.toString();
    }

    /**
     * 存某个字母的完整符号集合（空格分隔，按顺序取前两个绘制）。
     *
     * 不再用 KeyChoices.withPrimary 合并内置符号：那个语义会把内置的两个总补回来，
     * 用户无法删除它们。这里存什么就是什么，删光等于没有符号。
     */
    public static void setKeySymbols(Context context, String letter, String symbols) {
        if (letter == null || letter.isEmpty()) return;
        /* null 表示「恢复默认」（删键值），空串表示「一个符号都不留」（显式存空）。
           两者不能合并，否则删掉最后一个符号后默认值又回来。 */
        if (symbols == null) {
            ImeSettings.setKeySymbols(context, letter, null);
        } else {
            StringBuilder out = new StringBuilder();
            for (String part : symbols.trim().split("\\s+")) {
                if (part.isEmpty()) continue;
                if (out.length() > 0) out.append(' ');
                out.append(part);
            }
            ImeSettings.setKeySymbols(context, letter, out.toString());
        }
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 某个字母当前生效的符号（自定义优先，否则内置），JSON 数组。 */
    public static String currentKeySymbols(Context context, String letter) {
        org.json.JSONArray list = new org.json.JSONArray();
        String custom = ImeSettings.keySymbols(context, letter);
        /* custom == null 才是「没设过，用内置」；custom 为空串是「用户删光了」。 */
        String[] symbols = custom != null
                ? KeyChoices.split(custom) : KeyChoices.symbolsFor(letter, false);
        for (String s : symbols) list.put(s);
        return list.toString();
    }

    /** 恢复某个字母的默认符号。 */
    public static void resetKeySymbols(Context context, String letter) {
        if (letter == null || letter.isEmpty()) return;
        ImeSettings.setKeySymbols(context, letter, null);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /* ---- 回切服务：给 Bridge 用的公开静态入口 ---- */

    /** 回切服务（无障碍）当前状态机的一句话描述，与旧页 ReturnPage.stateText 同源。 */
    public static String returnStateText(Context context) {
        return ReturnPage.stateText(A11yLifecycle.get(context).currentState());
    }

    /** 回切服务状态码（0=不可用，1=可用），供前端开关的开关态使用。 */
    public static boolean returnReady(Context context) {
        return A11yLifecycle.get(context).currentState() == A11yLifecycle.State.READY;
    }

    /** 用户按开关：立即重置退避并重新拉起回切服务。 */
    public static void reviveReturn(Context context) {
        A11yLifecycle.get(context).revive();
    }

    /** 打开系统无障碍设置页（用户要手动授权时）。 */
    public static android.content.Intent accessibilitySettingsIntent() {
        return new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
    }

    /* 两个公开静态入口给 dev.xduo.enote.Bridge 用：ImeSettings 是包私有类，Bridge 在另一个包，
       直接调不到。这里只做转发，不改变存储语义（仍是 ImeSettings.target / setTarget）。 */
    public static String readTarget(Context context) {
        return ImeSettings.target(context);
    }

    public static void writeTarget(Context context, String id) {
        ImeSettings.setTarget(context, id == null ? "" : id);
    }

    /** 自动恢复（强保活）状态的一句话描述。 */
    public static String keeperStatus(Context context) {
        return !StrongKeeperService.wanted(context) ? "已关闭"
                : !StrongKeeperService.granted(context) ? "待授权"
                : StrongKeeperService.running() ? "已开启" : "已授权，等待服务启动";
    }

    /** 从前端触发「自动恢复无障碍」的交互流程（对话框在原生侧，因为要接 Shizuku 授权回调）。 */
    public static void manageRecoveryFrom(Context context) {
        context.startActivity(new android.content.Intent(context, SettingsActivity.class)
                .putExtra(EXTRA_RECOVERY, true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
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