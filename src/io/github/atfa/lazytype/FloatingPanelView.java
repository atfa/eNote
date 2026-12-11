package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.widget.FrameLayout;

/**
 * Panel surface for the floating keyboard. It paints the grab bar inside a reserved top strip and
 * intercepts touches on that strip, so grabbing the handle can never start a recording on the mic
 * (which sits just below it).
 */
final class FloatingPanelView extends FrameLayout {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bar = new RectF();
    private final int barWidth, barHeight, grabHeight;
    private float gripAlpha;
    private boolean grabAll;

    FloatingPanelView(Context context, int grabHeightDp) {
        super(context);
        barWidth = ImeSettings.dp(context, 42);
        barHeight = Math.max(2, ImeSettings.dp(context, 4));
        grabHeight = ImeSettings.dp(context, grabHeightDp);
        paint.setColor(0xFFFFFFFF);
    }

    void gripAlpha(float value) {
        float next = Math.max(0f, Math.min(1f, value));
        if (next == gripAlpha) return;
        gripAlpha = next;
        invalidate();
    }

    /** Collapsed dot: the whole surface is the handle. */
    void grabAll(boolean value) {
        grabAll = value;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (gripAlpha <= 0f) return;
        float centerX = getWidth() / 2f;
        float top = Math.max(2f, (grabHeight - barHeight) / 2f);
        bar.set(centerX - barWidth / 2f, top, centerX + barWidth / 2f, top + barHeight);
        paint.setAlpha(Math.round(255 * gripAlpha * .5f));
        canvas.drawRoundRect(bar, barHeight / 2f, barHeight / 2f, paint);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        // Taking the DOWN here keeps the mic from starting a capture when the user grabs the bar.
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && (grabAll || event.getY() < grabHeight)) return true;
        return super.onInterceptTouchEvent(event);
    }
}
