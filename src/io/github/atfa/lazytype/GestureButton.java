package io.github.atfa.lazytype;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Button;

/** The same gesture contract is used by the fallback bar and the overlay. */
class GestureButton extends Button {
    interface Actions { void write(); void borrow(); void pick(); }
    private static final int HOLD_MS = 350;
    private final Actions actions;
    private final int slop, swipe;
    private float x, y;
    private boolean tracking, moved;
    private boolean inputActions = true;
    private final Runnable showRelease = () -> { if (tracking && !moved) setText(R.string.release); };

    GestureButton(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        swipe = ImeSettings.dp(context, 56);
        setText(R.string.hold);
        setContentDescription(context.getString(R.string.gesture_help));
        setOnClickListener(view -> actions.pick());
    }
    void setInputActions(boolean enabled) {
        if (inputActions == enabled) return;
        reset();
        inputActions = enabled;
        setContentDescription(getContext().getString(enabled ? R.string.gesture_help : R.string.picker_label));
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!inputActions) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                reset(); tracking = true; x = event.getRawX(); y = event.getRawY();
                setPressed(true); postDelayed(showRelease, HOLD_MS); return true;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN: reset(); return true;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (!tracking) return true;
                float dx = Math.abs(event.getRawX() - x), dy = Math.abs(event.getRawY() - y);
                if (dx > slop || dy > slop) { moved = true; removeCallbacks(showRelease); }
                boolean horizontal = dx >= swipe && dx > dy * 1.5f;
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    if (moved) setText(horizontal ? R.string.borrow : R.string.hold);
                    return true;
                }
                boolean stationary = !moved;
                boolean held = event.getEventTime() - event.getDownTime() >= HOLD_MS;
                reset();
                if (horizontal) actions.borrow();
                else if (stationary && held) actions.write();
                else if (stationary) performClick();
                return true;
            default: return true;
        }
    }
    void reset() { tracking = false; moved = false; removeCallbacks(showRelease); setPressed(false); setText(R.string.hold); }
    @Override protected void onDetachedFromWindow() { reset(); super.onDetachedFromWindow(); }
}
