package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A separate, touch-through window above the microphone; it grows with the transcript and never resizes the editor. */
final class VoicePreviewOverlay {
    enum Phase {
        RECORDING("正在识别 · 松手输入", "请说话…", 0xf20b1a17, 0xff8ff0d0),
        TAP_RECORDING("正在识别 · 再点写入", "说完再点麦克风；上滑离开取消", 0xf20b1a17, 0xff8ff0d0),
        FINISHING("正在确认识别结果", "请稍候…", 0xf20d1a28, 0xffb9d4ff),
        POLISHING("正在润色…", "请稍候…", 0xf20d1a28, 0xffb9d4ff),
        EDIT("松手进入文字编辑", "将打开你选择的文字键盘", 0xf20d1a28, 0xffb9d4ff),
        CANCEL("松手取消", "不会写入任何文字", 0xf2231015, 0xffffb4bc);

        final String title, hint;
        final int background, accent;
        Phase(String title, String hint, int background, int accent) {
            this.title = title;
            this.hint = hint;
            this.background = background;
            this.accent = accent;
        }
    }

    /** A long take is readable up to this many trailing code points before the card starts scrolling. */
    private static final int MAX_POINTS = 600;
    /** Clear air between the keyboard panel and the preview card. */
    private static final int GAP_DP = 20, TOP_DP = 10;
    /** Fixed title row; fit() must reserve it in full or the first transcript line hides under it. */
    private static final int HEADER_DP = 40;

    private final Context context;
    private final WindowManager windows;
    /** Preview colours: rewritten units vs text the recognizer has only just produced. */
    static final int POLISHED = 0xff8ff0d0, RAW = 0xb8e6f2ed;

    private LinearLayout card, header;
    private ScrollView scroll;
    private TextView title, body, cancelPolish;
    private VoiceWaveView wave;
    private VoiceCancelDot dot;
    private GradientDrawable background;
    private WindowManager.LayoutParams params;
    private Phase phase;
    private CharSequence transcript = "";
    private int anchorTop, screenWidth, screenHeight, available, gap = 1;
    private boolean added;

    VoicePreviewOverlay(Context context, WindowManager windows) {
        this.context = context;
        this.windows = windows;
    }

    void show(Phase next, View anchor) {
        if (card == null) {
            if (!anchor.isAttachedToWindow() || anchor.getDisplay() == null) return;
            Point screen = new Point();
            anchor.getDisplay().getRealSize(screen);
            int[] position = new int[2];
            anchor.getLocationOnScreen(position);
            int width = Math.min(dp(340), Math.max(1, screen.x - dp(24)));
            int gap = dp(GAP_DP), top = dp(TOP_DP);
            int room = position[1] - gap - top;
            if (room < dp(54)) return;
            screenWidth = screen.x;
            screenHeight = screen.y;
            anchorTop = position[1];
            this.gap = gap;
            available = room;
            params = new WindowManager.LayoutParams(width, Math.min(dp(100), room),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            // Screen-centred (slightly above), not tied to wherever the panel sits.
            params.x = Math.max(dp(12), (screen.x - width) / 2);
            params.y = yFor(params.height);
            params.setTitle("LazytypeVoicePreview");
            build();
            windows.addView(card, params);
            added = true;
            phase = next;
            render();
            return;
        }
        if (next != phase) {
            phase = next;
            render();
        }
    }

    private void build() {
        card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        card.setPadding(dp(16), dp(9), dp(16), dp(9));
        card.setAlpha(.98f);
        background = new GradientDrawable();
        background.setCornerRadius(dp(20));
        card.setBackground(background);

        header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(context);
        title.setTextSize(11.5f);
        title.setLetterSpacing(.05f);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        title.setIncludeFontPadding(false);
        title.setSingleLine(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        dot = new VoiceCancelDot(context);
        header.addView(dot, new LinearLayout.LayoutParams(dp(30), dp(30)));
        cancelPolish = new TextView(context);
        cancelPolish.setText("取消润色，直接上屏");
        cancelPolish.setTextColor(0xffffffff);
        cancelPolish.setTextSize(12);
        cancelPolish.setPadding(dp(8), dp(8), dp(8), dp(8));
        cancelPolish.setOnClickListener(view -> {
            LazyIme ime = LazyIme.current();
            if (ime != null) ime.cancelPolishAndCommit();
        });
        header.addView(cancelPolish, new LinearLayout.LayoutParams(-2, -2));
        card.addView(header, new LinearLayout.LayoutParams(-1, dp(HEADER_DP)));

        scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        body = new TextView(context);
        body.setTextSize(16.5f);
        body.setLineSpacing(0f, 1.28f);
        body.setIncludeFontPadding(false);
        body.setTextColor(0xFFF4FBF8);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        card.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        wave = new VoiceWaveView(context);
        wave.setVisibility(View.GONE);
        card.addView(wave, new LinearLayout.LayoutParams(-1, dp(VoiceWaveView.HEIGHT_DP)));
    }

    void transcript(CharSequence value) {
        if (card == null || value.length() == 0) return;
        int points = Character.codePointCount(value, 0, value.length());
        if (points <= MAX_POINTS) {
            transcript = value;
        } else {
            int from = Character.offsetByCodePoints(value, 0, points - MAX_POINTS);
            transcript = new android.text.SpannableStringBuilder("…\u2009")
                    .append(new android.text.SpannableStringBuilder(value, from, value.length()));
        }
        render();
    }

    /** Progress toward the cancel distance, 0..1; drives the cancel dot without changing the phase. */
    /** Bottom mode has no panel anchor: place the same card at the screen centre, slightly above it. */
    void showCentered(Phase next) {
        if (card == null) {
            Point screen = new Point();
            windows.getDefaultDisplay().getRealSize(screen);
            int width = Math.min(dp(340), Math.max(1, screen.x - dp(24)));
            screenWidth = screen.x;
            screenHeight = screen.y;
            // No panel below to avoid; yFor() then keeps the card at the screen centre.
            anchorTop = screen.y;
            gap = dp(GAP_DP);
            available = Math.max(dp(64), screen.y / 2);
            params = new WindowManager.LayoutParams(width, Math.min(dp(100), available),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            params.x = Math.max(dp(12), (screen.x - width) / 2);
            params.y = yFor(params.height);
            params.setTitle("LazytypeVoicePreview");
            build();
            windows.addView(card, params);
            added = true;
            phase = next;
            render();
            return;
        }
        if (next != phase) {
            phase = next;
            render();
        }
    }

    void progress(float value) {
        if (card == null || dot.getVisibility() != View.VISIBLE) return;
        dot.progress(value);
    }

    void volume(float level) {
        if (card == null || wave.getVisibility() != View.VISIBLE) return;
        wave.level(level);
    }

    private void render() {
        background.setColor(phase.background);
        background.setStroke(dp(1), (phase.accent & 0x00FFFFFF) | 0x33000000);
        title.setTextColor(phase.accent);
        title.setText(phase.title);
        boolean speaking = phase == Phase.RECORDING || phase == Phase.TAP_RECORDING || phase == Phase.FINISHING || phase == Phase.POLISHING;
        body.setText(speaking && transcript.length() > 0 ? transcript : phase.hint);
        cancelPolish.setVisibility(phase == Phase.POLISHING ? View.VISIBLE : View.GONE);
        if (phase == Phase.POLISHING) params.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else params.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        windows.updateViewLayout(card, params);
        boolean cancelVisible = phase == Phase.RECORDING || phase == Phase.TAP_RECORDING || phase == Phase.CANCEL;
        dot.setVisibility(cancelVisible ? View.VISIBLE : View.GONE);
        dot.active(phase == Phase.CANCEL);
        if (speaking) {
            wave.accent(phase.accent);
            wave.show();
            wave.setVisibility(View.VISIBLE);
        } else {
            wave.hide();
            wave.setVisibility(View.GONE);
        }
        fit();
        if (speaking) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** Centre of the screen, nudged up a little; never allowed to cover the panel below. */
    private int yFor(int height) {
        int centered = screenHeight / 2 - height / 2 - dp(24);
        int abovePanel = anchorTop - gap - height;
        return Math.max(dp(16), Math.min(centered, abovePanel));
    }

    /** Grows the window to fit the transcript, capped by the space above the microphone, then shows the tail. */
    private void fit() {
        int inner = params.width - card.getPaddingLeft() - card.getPaddingRight();
        body.measure(View.MeasureSpec.makeMeasureSpec(inner, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int content = body.getMeasuredHeight();
        if (wave.getVisibility() == View.VISIBLE) content += dp(VoiceWaveView.HEIGHT_DP);
        int desired = dp(HEADER_DP) + content + card.getPaddingTop() + card.getPaddingBottom();
        int height = Math.max(dp(64), Math.min(available, desired));
        if (height == params.height) return;
        params.height = height;
        params.y = yFor(height);
        windows.updateViewLayout(card, params);
    }

    void hide() {
        LinearLayout old = card;
        card = header = null;
        title = body = cancelPolish = null;
        scroll = null;
        dot = null;
        if (wave != null) wave.hide();
        wave = null;
        background = null;
        params = null;
        phase = null;
        transcript = "";
        boolean attached = added;
        added = false;
        if (old != null && attached) windows.removeViewImmediate(old);
    }

    private int dp(int value) { return ImeSettings.dp(context, value); }
}
