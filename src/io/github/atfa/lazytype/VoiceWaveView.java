package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Scrolling volume bars drawn on the overlay background; raw levels are smoothed here, not in the recorder. */
final class VoiceWaveView extends View {
    static final int HEIGHT_DP = 30;
    private static final int BARS = 56, TICK_MS = 45;

    private final float[] samples = new float[BARS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable ticker;
    private final int minHeight, barWidth, gap, dpHeight;
    private float level, target;
    private boolean running;

    VoiceWaveView(Context context) {
        super(context);
        barWidth = ImeSettings.dp(context, 3);
        gap = ImeSettings.dp(context, 3);
        minHeight = ImeSettings.dp(context, 2);
        dpHeight = ImeSettings.dp(context, HEIGHT_DP);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x99ffffff);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        ticker = new Runnable() {
            @Override public void run() {
                if (!running) return;
                level += (target - level) * (target > level ? .7f : .22f);
                if (Math.abs(level - target) < .002f) level = target;
                System.arraycopy(samples, 1, samples, 0, BARS - 1);
                samples[BARS - 1] = level;
                invalidate();
                postDelayed(this, TICK_MS);
            }
        };
    }

    /** Perceptual loudness curve: normal speech reaches near-full height, background noise stays flat. */
    static float level(byte[] buffer, int read) {
        int count = read / 2;
        if (count < 1) return 0f;
        long sum = 0;
        for (int i = 0; i + 1 < read; i += 2) {
            int sample = (short) ((buffer[i] & 255) | (buffer[i + 1] << 8));
            sum += (long) sample * sample;
        }
        float rms = (float) Math.sqrt((double) sum / count);
        return rms < 90f ? 0f : Math.min(1f, (float) Math.pow(rms / 32768d, .32) * 1.45f);
    }

    void accent(int color) { paint.setColor(color); }

    void level(float value) { target = Math.max(0f, Math.min(1f, value)); }

    void show() {
        if (running) return;
        running = true;
        postDelayed(ticker, TICK_MS);
    }

    void hide() {
        running = false;
        removeCallbacks(ticker);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(View.MeasureSpec.getSize(widthSpec), dpHeight);
    }

    @Override protected void onDraw(Canvas canvas) {
        int width = getWidth(), height = getHeight();
        if (width <= 0 || height <= minHeight) return;
        int count = Math.max(1, Math.min(BARS, width / (barWidth + gap)));
        float step = (float) width / count;
        float bar = Math.min(barWidth, step * .7f);
        float max = height - minHeight;
        float radius = bar / 2f;
        for (int i = 0; i < count; i++) {
            float value = samples[BARS - count + i];
            float h = Math.max(minHeight, value * max);
            float left = i * step + (step - bar) / 2f;
            canvas.drawRoundRect(left, (height - h) / 2f, left + bar, (height + h) / 2f, radius, radius, paint);
        }
    }
}
