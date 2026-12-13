package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

/**
 * A non-interactive drawing of the letter keyboard with the current appearance settings: key height,
 * spacing, border, key colour and whether the rows are split for a wide screen.
 *
 * It shares {@link KeyboardLayout} with the real keyboard, so the split rows and the repeated keys
 * are the same ones the user will type on. Nothing here accepts touch.
 */
final class KeyboardPreview extends View {
    private static final float[] PUNCT_WEIGHTS = {3, 2, 10, 2, 3};

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 候选词行与语音行各用一支专用画笔：共用 text 会在画完示例后把字号留给后面的按键，
        拖动「候选词字号」时整块键盘的字都跟着变（旧实现的缺陷）。 */
    private final Paint voiceText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint candidateText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final GradientDrawable cap = new GradientDrawable();
    private String[] slotLabels = new String[LetterKeyboard.KB_SLOTS];
    /** The bottom row preview follows the language switch like the real keyboard does. */
    private final String[] punctuation = new String[]{"123", "，", "␣", "。", "↵"};
    private int keyHeight, gap, splitGap, sideMargin, keyColor, candidateSp, voiceSp;
    private boolean border, split;

    KeyboardPreview(Context context) {
        super(context);
        text.setTextAlign(Paint.Align.CENTER);
        stroke.setStyle(Paint.Style.STROKE);
        cap.setCornerRadius(Ui.dp(context, 10));
        reload();
    }

    /** Re-reads the appearance settings; call after a slider or switch changes. */
    void reload() {
        Context context = getContext();
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        keyHeight = ImeSettings.dp(context, ImeSettings.kbKeyHeight(context));
        gap = ImeSettings.dp(context, ImeSettings.kbKeyGap(context));
        keyColor = ImeSettings.kbKeyColor(context);
        border = ImeSettings.kbKeyBorder(context);
        candidateSp = ImeSettings.kbCandidateFontSize(context);
        voiceSp = ImeSettings.kbVoiceFontSize(context);
        split = KeyboardLayout.split(ImeSettings.kbSplitMode(context),
                Math.round(metrics.widthPixels / metrics.density));
        splitGap = Math.round(metrics.widthPixels * ImeSettings.kbSplitPercent(context) / 100f);
        sideMargin = Math.max(ImeSettings.dp(context, 5), KeyboardLayout.sideMarginPx(
                metrics.widthPixels, Math.round(metrics.widthPixels / metrics.density),
                ImeSettings.kbSideMargin(context), ImeSettings.dp(context, 5)));
        for (int slot = 0; slot < slotLabels.length; slot++) {
            QuickAction action = ImeSettings.kbSlot(context, slot);
            slotLabels[slot] = action == QuickAction.MICROPHONE ? "🎙"
                    : action == QuickAction.LANGUAGE ? (ImeSettings.englishMode(context) ? "EN" : "ZH")
                    : action.glyph;
        }
        boolean latin = ImeSettings.englishMode(context);
        punctuation[1] = KeyChoices.comma(latin);
        punctuation[3] = KeyChoices.period(latin);
        stroke.setStrokeWidth(Math.max(1, gap / 3f));
        requestLayout();
        invalidate();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = sampleHeight() + 5 * (keyHeight + 2 * gap) + 2 * gap;
        setMeasuredDimension(width, height);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        /* 左右留白：与真实键盘一致，所有行在两侧各缩进 sideMargin。
           用 canvas 平移比给每个 drawRow 传偏移简单，也不会漏掉某个分支。 */
        canvas.save();
        canvas.translate(sideMargin, 0);
        int drawWidth = getWidth() - sideMargin * 2;
        /* 按键标签的字号由「键盘字号」决定，每次绘制前显式设定：示例行改写的是专用画笔，
           但这里仍然自己设一次，免得以后有人再加一行改写 text 时又把这个不变量破掉。 */
        text.setTextSize(dp(ImeSettings.kbFontSize(getContext())));
        int width = drawWidth;
        float y = drawSamples(canvas, width);
        drawToolbar(canvas, width, y);
        y += keyHeight + 2 * gap;
        for (int row = 1; row <= 3; row++) {
            drawLetterRow(canvas, row, width, y);
            y += keyHeight + 2 * gap;
        }
        drawRow(canvas, 0, width, y, punctuation, PUNCT_WEIGHTS);
        canvas.restore();
    }

    private int dp(float sp) { return Math.round(sp * getResources().getDisplayMetrics().scaledDensity); }

    private int lineHeight(float sp) { return Math.round(dp(sp) * 1.7f); }

    private int sampleHeight() { return lineHeight(voiceSp) + lineHeight(candidateSp); }

    /** Sample transcript and candidate strip, so those two sliders are visible here as well. */
    private float drawSamples(Canvas canvas, int width) {
        float y = gap;
        voiceText.setTextAlign(Paint.Align.LEFT);
        voiceText.setTextSize(dp(voiceSp));
        voiceText.setColor(0xFF8FF0D0);
        canvas.drawText("语音输入 · 识别文字示例", gap * 3, y + dp(voiceSp), voiceText);
        y += lineHeight(voiceSp);
        candidateText.setTextAlign(Paint.Align.LEFT);
        candidateText.setTextSize(dp(candidateSp));
        candidateText.setColor(0xFFF2FBF8);
        canvas.drawText("nihao   你好   拟好   尼", gap * 3, y + dp(candidateSp), candidateText);
        return y + lineHeight(candidateSp);
    }

    /** Ten slots in one row, or five per side once the keyboard is split. */
    private void drawToolbar(Canvas canvas, int width, float y) {
        int halfCount = slotLabels.length / 2;
        if (!split) {
            float[] weights = new float[slotLabels.length];
            java.util.Arrays.fill(weights, 1f);
            drawRow(canvas, 0, width, y, slotLabels, weights);
            return;
        }
        float[] weights = new float[halfCount];
        java.util.Arrays.fill(weights, 1f);
        int half = (width - splitGap) / 2;
        drawRow(canvas, 0, half, y, java.util.Arrays.copyOfRange(slotLabels, 0, halfCount), weights);
        drawRow(canvas, half + splitGap, half, y,
                java.util.Arrays.copyOfRange(slotLabels, halfCount, slotLabels.length), weights);
    }

    /** Single column keeps the staggered rows; split draws both halves with the shared gap. */
    private void drawLetterRow(Canvas canvas, int row, int width, float y) {
        if (!split) {
            String[] keys = rowKeys(row, true);
            if (row == 1) {
                drawRow(canvas, 0, width, y, keys, fill(keys.length, 2f));
                return;
            }
            float[] weights = new float[keys.length + 2];
            for (int i = 0; i < weights.length; i++) weights[i] = 2f;
            // The home row keeps the original 1-unit spacers so the preview matches the keyboard.
            if (row == 2) { weights[0] = 1f; weights[weights.length - 1] = 1f; }
            if (row == 3) { weights[0] = 3f; weights[weights.length - 1] = 3f; }
            String[] labels = new String[weights.length];
            int offset = 0;
            labels[offset++] = row == 3 ? "⇧" : "";
            for (String key : keys) labels[offset++] = key;
            labels[offset] = row == 3 ? "⌫" : "";
            drawRow(canvas, 0, width, y, labels, weights);
            return;
        }
        int half = (width - splitGap) / 2;
        String[] left = KeyboardLayout.row(row, true, false);
        String[] right = KeyboardLayout.row(row, true, true);
        float[] leftWeights = new float[left.length + (row == 3 ? 1 : 0)];
        float[] rightWeights = new float[right.length + (row == 3 ? 1 : 0)];
        String[] leftLabels = new String[leftWeights.length];
        String[] rightLabels = new String[rightWeights.length];
        int index = 0;
        if (row == 3) { leftWeights[index] = 3f; leftLabels[index++] = "⇧"; }
        for (String key : left) { leftWeights[index] = 2f; leftLabels[index++] = key; }
        index = 0;
        for (String key : right) { rightWeights[index] = 2f; rightLabels[index++] = key; }
        if (row == 3) { rightWeights[index] = 3f; rightLabels[index] = "⌫"; }
        drawRow(canvas, 0, half, y, leftLabels, leftWeights);
        drawRow(canvas, half + splitGap, half, y, rightLabels, rightWeights);
    }

    private String[] rowKeys(int row, boolean single) {
        String[] keys = KeyboardLayout.row(row, false, false);
        return keys;
    }

    private float[] fill(int count, float weight) {
        float[] weights = new float[count];
        java.util.Arrays.fill(weights, weight);
        return weights;
    }

    /** Lays out one row of keys from {@code startX}, each cell scaled by its weight. */
    private void drawRow(Canvas canvas, int startX, int width, float y, String[] labels, float[] weights) {
        float total = 0;
        for (float weight : weights) total += weight;
        if (total <= 0) return;
        float x = startX;
        for (int i = 0; i < labels.length; i++) {
            float cell = width * weights[i] / total;
            if (labels[i] != null && !labels[i].isEmpty()) {
                rect.set(x + gap, y + gap, x + cell - gap, y + keyHeight + gap);
                cap.setColor(keyColor);
                cap.setBounds((int) rect.left, (int) rect.top, (int) rect.right, (int) rect.bottom);
                cap.draw(canvas);
                if (border) {
                    stroke.setColor(0x2EFFFFFF);
                    canvas.drawRoundRect(rect, Ui.dp(getContext(), 10), Ui.dp(getContext(), 10), stroke);
                }
                text.setColor(0xFFE9FFF7);
                canvas.drawText(labels[i], rect.centerX(),
                        rect.centerY() + text.getTextSize() * 0.35f, text);
            }
            x += cell;
        }
    }
}
