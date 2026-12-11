package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

/** Explicit cancel target: the ring fills as the finger nears the cancel distance, then goes solid. */
final class VoiceCancelDot extends View {
    private static final int IDLE = 0x66ffc7ca, ACTIVE = 0xffffc7ca, SOLID = 0xffd64550;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int size, stroke;
    private float progress;
    private boolean active;

    VoiceCancelDot(Context context) {
        super(context);
        size = ImeSettings.dp(context, 30);
        stroke = ImeSettings.dp(context, 2);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(stroke);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTextSize(ImeSettings.dp(context, 9));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void active(boolean value) {
        if (active == value) return;
        active = value;
        invalidate();
    }

    void progress(float value) {
        float next = Math.max(0f, Math.min(1f, value));
        if (next == progress) return;
        progress = next;
        invalidate();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(size, size);
    }

    @Override protected void onDraw(Canvas canvas) {
        float radius = size / 2f - stroke;
        boolean full = active || progress >= 1f;
        fill.setColor(full ? SOLID : 0x00000000);
        if (full) canvas.drawCircle(size / 2f, size / 2f, radius, fill);
        ring.setColor(full ? SOLID : (progress > 0f ? ACTIVE : IDLE));
        if (progress > 0f && !full) {
            canvas.drawArc(size / 2f - radius, size / 2f - radius, size / 2f + radius, size / 2f + radius,
                    -90f, 360f * progress, false, ring);
        } else {
            canvas.drawCircle(size / 2f, size / 2f, radius, ring);
        }
        label.setColor(full ? Color.WHITE : ACTIVE);

        Paint.FontMetrics metrics = label.getFontMetrics();
        canvas.drawText("取消", size / 2f, size / 2f - (metrics.ascent + metrics.descent) / 2f, label);
    }
}
