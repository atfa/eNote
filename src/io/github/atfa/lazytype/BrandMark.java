package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * The five-bar voice mark, matching the launcher icon: inside a jade-ink badge on the settings hero,
 * bare over the collapsed floating dot.
 */
final class BrandMark extends View {
    private static final float[] HEIGHTS = {.30f, .52f, .80f, .52f, .30f};
    private static final int[] ALPHA = {160, 220, 255, 220, 160};

    private final Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final boolean badge;
    private Shader plateShader, barShader;

    BrandMark(Context context, boolean badge) {
        super(context);
        this.badge = badge;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        plate.setStyle(Paint.Style.FILL);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(1f, Ui.dp(context, 1)));
        ring.setColor(0x1FFFFFFF);
        bar.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        plateShader = new LinearGradient(0, 0, width, height,
                0xFF0B1719, 0xFF155443, Shader.TileMode.CLAMP);
        barShader = new LinearGradient(0, height * .16f, 0, height * .84f,
                0xFFFFFFFF, 0xFF6FE7C1, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        float width = getWidth(), height = getHeight();
        float unit = Math.min(width, height);
        if (unit <= 0) return;
        float radius = unit * .30f;
        if (badge) {
            box.set(0, 0, width, height);
            plate.setShader(plateShader);
            canvas.drawRoundRect(box, radius, radius, plate);
            box.inset(ring.getStrokeWidth() / 2f, ring.getStrokeWidth() / 2f);
            canvas.drawRoundRect(box, radius - ring.getStrokeWidth() / 2f,
                    radius - ring.getStrokeWidth() / 2f, ring);
        }
        bar.setShader(barShader);
        bar.setStrokeWidth(unit * .085f);
        float gap = unit * .135f;
        float start = width / 2f - 2f * gap;
        float center = height / 2f;
        for (int i = 0; i < HEIGHTS.length; i++) {
            float half = HEIGHTS[i] * unit / 2f;
            bar.setAlpha(ALPHA[i]);
            canvas.drawLine(start + i * gap, center - half, start + i * gap, center + half, bar);
        }
    }
}
