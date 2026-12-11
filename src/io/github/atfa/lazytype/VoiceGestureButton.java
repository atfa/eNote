package io.github.atfa.lazytype;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Paint;
import android.graphics.drawable.RippleDrawable;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.TextView;

/** Voice gestures are exclusive to the overlay; the fallback bar keeps its text button. */
final class VoiceGestureButton extends GestureButton {
    interface VoiceActions {
        boolean start(boolean prompt); void stop(); void cancel(); void borrow();
        boolean heard(); boolean active();
        void feedback(VoicePreviewOverlay.Phase phase, float progress);
        void dismissFeedback();
    }
    private static final int ICON_DP = 36;
    /** Releases before the long-press threshold are a tap: their audio is discarded and one space is typed. */
    private static final int TAP_MS = 350;
    private static final int HOLD_MS = 350;

    private final VoiceActions voice;
    private final int slop, swipe, cancelDistance;
    private final Drawable mic;
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** True from the moment a take starts until its text (and rewrite) has landed. */
    private boolean busy;
    /** 0 = polish off (all gray), 1 = light, 2 = medium, 3 = strong. */
    private int polishState;
    private boolean enabled = true, tracking, moved, started, attemptedHold;
    /** Tap-to-talk: a tap latches the running capture, so the next press ends it instead of holding to talk. */
    private boolean latched, stopping;
    private float x, y;
    private final Runnable hold;

    VoiceGestureButton(Context context, Actions actions, VoiceActions voice) {
        super(context, actions); this.voice = voice;
        setText("");
        setGravity(android.view.Gravity.CENTER);
        setIncludeFontPadding(false);
        mic = context.getDrawable(R.drawable.ic_mic);
        if (mic != null) mic.setTint(0xFFE9FFF7);
        hold = () -> {
            if (!tracking || moved) return;
            attemptedHold = true;
            // The mic already runs from the press; only a real hold may ask for mic/model setup.
            if (!started) started = this.voice.start(true);
        };
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        swipe = ImeSettings.dp(context, 56);
        cancelDistance = ImeSettings.dp(context, 88);
    }

    /** The mic spans two grid cells in both directions, so it gets its own rounded boundary. */
    static void styleMic(TextView view, int radiusDp) {
        GradientDrawable body = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x472FD6A8, 0x1A2FD6A8});
        body.setCornerRadius(ImeSettings.dp(view.getContext(), radiusDp));
        body.setStroke(ImeSettings.dp(view.getContext(), 1), 0x4D8FF0D0);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(ImeSettings.dp(view.getContext(), radiusDp));
        mask.setColor(Color.WHITE);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40B9FBE4), body, mask));
    }

    /** The overlay button never shows a label, so parent resets cannot bring "按住说话" back. */
    @Override public void setText(CharSequence text, BufferType type) {
        super.setText("", type);
    }

    @Override void setInputActions(boolean value) { super.setInputActions(value); enabled = value; }

    /** Shown while the recognizer or the rewriter is still working, so the user waits before sending. */
    void setBusy(boolean value) {
        if (busy == value) return;
        busy = value;
        postInvalidateOnAnimation();
    }

    /** 0 turns every dot gray, which is the only state that says polish is off. */
    void setPolishState(int level) {
        if (polishState == level) return;
        polishState = level;
        invalidate();
    }

    /** Painted here instead of as a compound drawable so it is centred in the exact button box. */
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mic == null) return;
        int size = Math.min(ImeSettings.dp(getContext(), ICON_DP), Math.min(getWidth(), getHeight()));
        int left = (getWidth() - size) / 2, top = (getHeight() - size) / 2;
        mic.setBounds(left, top, left + size, top + size);
        mic.draw(canvas);
        dots(canvas);
        spinner(canvas);
    }

    /** A slowly turning ring: the take is still being transcribed or rewritten. */
    private void spinner(Canvas canvas) {
        if (!busy) return;
        int size = Math.min(ImeSettings.dp(getContext(), ICON_DP), Math.min(getWidth(), getHeight()));
        float radius = size / 2f + ImeSettings.dp(getContext(), 4);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(ImeSettings.dp(getContext(), 2));
        ring.setColor(0xff8ff0d0);
        float centerX = getWidth() / 2f, centerY = getHeight() / 2f;
        float start = (android.os.SystemClock.uptimeMillis() % 1400) * 360f / 1400f;
        canvas.drawArc(centerX - radius, centerY - radius, centerX + radius, centerY + radius,
                start, 260f, false, ring);
        postInvalidateOnAnimation();
    }

    /** Three small dots under the icon: green light, yellow medium, red strong, gray when polish is off. */
    private void dots(Canvas canvas) {
        final int[] colors = {0xff8ff0d0, 0xfff3ce8e, 0xfff58f97};
        int radius = ImeSettings.dp(getContext(), 3), gap = ImeSettings.dp(getContext(), 5);
        int filled = Math.max(0, Math.min(3, polishState));
        int total = 3 * radius * 2 + 2 * gap;
        int centerX = getWidth() / 2, centerY = getHeight() - ImeSettings.dp(getContext(), 8);
        if (centerY - radius < 0 || total > getWidth()) return;
        for (int i = 0; i < 3; i++) {
            dot.setColor(i < filled ? colors[i] : 0x33ffffff);
            canvas.drawCircle(centerX - total / 2 + radius + i * (radius * 2 + gap), centerY, radius, dot);
        }
    }

    /** The preview wording depends on whether the capture waits for a second tap or for the finger to lift. */
    VoicePreviewOverlay.Phase activePhase() {
        return latched ? VoicePreviewOverlay.Phase.TAP_RECORDING : VoicePreviewOverlay.Phase.RECORDING;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!enabled) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: return down(event);
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN: reset(); return true;
            case MotionEvent.ACTION_MOVE: return move(event);
            case MotionEvent.ACTION_UP: return up(event);
            default: return true;
        }
    }

    private boolean down(MotionEvent event) {
        // A latched capture is ended by this press. A latch whose recorder already wrote by itself is stale.
        boolean stop = latched && voice.active();
        if (stop) {
            removeCallbacks(hold);
        } else {
            latched = false;
            reset();
            started = voice.start(false);
            postDelayed(hold, HOLD_MS);
        }
        tracking = true; moved = false; attemptedHold = false; stopping = stop;
        x = event.getRawX(); y = event.getRawY();
        setPressed(true);
        return true;
    }

    private boolean move(MotionEvent event) {
        if (!tracking) return true;
        float dx = event.getRawX() - x, dy = event.getRawY() - y;
        if (Math.abs(dx) > slop || Math.abs(dy) > slop) { moved = true; removeCallbacks(hold); }
        VoiceGesture.Direction dir = VoiceGesture.direction(dx, dy, swipe, cancelDistance);
        VoicePreviewOverlay.Phase phase = phaseFor(dir);
        if (started || phase != VoicePreviewOverlay.Phase.RECORDING)
            voice.feedback(phase, progress(dir, dx, dy));
        return true;
    }

    private boolean up(MotionEvent event) {
        if (!tracking) return true;
        float dx = event.getRawX() - x, dy = event.getRawY() - y;
        if (Math.abs(dx) > slop || Math.abs(dy) > slop) { moved = true; removeCallbacks(hold); }
        VoiceGesture.Direction dir = VoiceGesture.direction(dx, dy, swipe, cancelDistance);
        boolean tap = !moved && event.getEventTime() - event.getDownTime() < TAP_MS;
        boolean wasStarted = started, stop = stopping;
        tracking = false; stopping = false;
        if (stop) { stopLatched(dir, wasStarted); return true; }
        VoiceGesture.Outcome outcome = VoiceGesture.outcome(dir, wasStarted, voice.heard(), tap,
                ImeSettings.tapToTalk(getContext()));
        started = false;
        switch (outcome) {
            case LATCH:
                latched = true; started = wasStarted;
                voice.feedback(VoicePreviewOverlay.Phase.TAP_RECORDING, 0f);
                break;
            case FINISH:
                voice.feedback(VoicePreviewOverlay.Phase.FINISHING, 0f);
                voice.stop();
                break;
            case BORROW:
                discard(wasStarted);
                voice.borrow();
                break;
            case CLICK:
                discard(wasStarted);
                performClick();
                break;
            default:
                discard(wasStarted);
                break;
        }
        setPressed(false);
        return true;
    }

    /** The latched capture ends on this release: a plain tap writes it, vertical travel discards it, horizontal borrows. */
    private void stopLatched(VoiceGesture.Direction dir, boolean wasStarted) {
        latched = false; started = false;
        switch (VoiceGesture.stopOutcome(dir, wasStarted)) {
            case FINISH:
                voice.feedback(VoicePreviewOverlay.Phase.FINISHING, 0f);
                voice.stop();
                break;
            case BORROW:
                discard(wasStarted);
                voice.borrow();
                break;
            default:
                discard(wasStarted);
                break;
        }
        setPressed(false);
    }

    private void discard(boolean wasStarted) {
        if (wasStarted) voice.cancel();
        voice.dismissFeedback();
    }

    private static VoicePreviewOverlay.Phase phaseFor(VoiceGesture.Direction dir) {
        switch (dir) {
            case HORIZONTAL: return VoicePreviewOverlay.Phase.EDIT;
            case UP: case DOWN: return VoicePreviewOverlay.Phase.CANCEL;
            default: return VoicePreviewOverlay.Phase.RECORDING;
        }
    }

    private float progress(VoiceGesture.Direction dir, float dx, float dy) {
        if (dir == VoiceGesture.Direction.NONE) return 0f;
        float limit = dir == VoiceGesture.Direction.HORIZONTAL ? swipe : cancelDistance;
        return Math.min(1f, Math.max(Math.abs(dx), Math.abs(dy)) / limit);
    }

    @Override void reset() {
        if (voice != null) {
            if (started) voice.cancel();
            voice.dismissFeedback();
        }
        clearTouch();
    }

    private void clearTouch() {
        if (hold != null) removeCallbacks(hold);
        tracking = false; started = false; moved = false; attemptedHold = false;
        latched = false; stopping = false;
        busy = false;
        super.reset();
    }
}
