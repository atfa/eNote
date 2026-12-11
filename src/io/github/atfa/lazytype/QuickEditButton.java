package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.Display;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Button;

/** One action on tap, or bounded-rate repeats while held in the same editor. */
final class QuickEditButton extends Button {
    /** Lets the keyboard consume an action while it is composing (for example space picks a candidate). */
    interface Interceptor { boolean onAction(QuickAction action); }

    private final Display display;
    private final int slop;
    private QuickAction action = QuickAction.HIDDEN;
    private Interceptor interceptor;
    private LazyIme pressedIme;
    private long pressedEditor, clickEditor = -1;
    private final QuickRepeat repeat = new QuickRepeat();
    private final Runnable repeatKey = this::repeatKey;
    private Drawable icon;
    private int iconSize;

    QuickEditButton(Context context, Display display) {
        super(context);
        this.display = display;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setOnClickListener(view -> {
            LazyIme ime = LazyIme.current();
            if (ime == null) return;
            if (action.typesText()) KeyFeedback.press(this);
            if (interceptor != null && interceptor.onAction(action)) return;
            ime.quickEdit(display, action, clickEditor, true);
        });
    }

    void setInterceptor(Interceptor next) { interceptor = next; }

    void configure(QuickAction next) {
        if (action != next) cancelTouch();
        action = next;
        int res = action == QuickAction.COLLAPSE ? R.drawable.ic_collapse
                : action == QuickAction.SETTINGS ? R.drawable.ic_settings
                : action == QuickAction.SWITCH_IME ? R.drawable.ic_keyboard : 0;
        icon = null;
        if (res != 0) {
            icon = getContext().getDrawable(res);
            if (icon != null) icon.setTint(0xFFE9FFF7);
            iconSize = ImeSettings.dp(getContext(), 20);
        }
        setText(icon == null ? glyph(action) : "");
        setContentDescription(action.label);
        invalidate();
    }

    /** The enter key follows the editor's action (发送 / 搜索) without changing what it does. */
    void face(String glyph, String label) {
        setText(glyph);
        setContentDescription(label);
    }

    /** The strength key is stateful: it shows 弱 / 中 / 强 for the level it will apply. */
    private String glyph(QuickAction action) {
        if (action == QuickAction.STRENGTH) {
            return QuickAction.strengthGlyph(ImeSettings.polishLevel(getContext()));
        }
        if (action == QuickAction.LANGUAGE) {
            return ImeSettings.englishMode(getContext()) ? "EN" : "ZH";
        }
        return action.glyph;
    }

    /** Icons are painted here rather than as compound drawables, so every key keeps identical bounds. */
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (icon == null) return;
        int size = Math.min(iconSize, Math.min(getWidth(), getHeight()));
        int left = (getWidth() - size) / 2, top = (getHeight() - size) / 2;
        icon.setBounds(left, top, left + size, top + size);
        icon.draw(canvas);
    }

    void cancelTouch() {
        removeCallbacks(repeatKey);
        repeat.cancel();
        pressedIme = null;
        setPressed(false);
    }

    private boolean sameEditor() {
        return pressedIme != null && pressedIme == LazyIme.current()
                && pressedIme.editorGeneration(display) == pressedEditor;
    }

    private void repeatKey() {
        if (!sameEditor() || !isShown() || !repeat.tick()) { cancelTouch(); return; }
        if (action.typesText()) KeyFeedback.press(this);
        boolean done = interceptor != null && interceptor.onAction(action);
        if (!done) done = pressedIme.quickEdit(display, action, pressedEditor, true);
        if (done) postDelayed(repeatKey, QuickRepeat.INTERVAL_MS);
        else cancelTouch();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelTouch();
                pressedIme = LazyIme.current();
                if (pressedIme == null) return true;
                pressedEditor = pressedIme.editorGeneration(display);
                if (pressedEditor < 0) { cancelTouch(); return true; }
                repeat.start();
                setPressed(true);
                if (action.repeats()) postDelayed(repeatKey, QuickRepeat.INITIAL_MS);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!within(event)) cancelTouch();
                return true;
            case MotionEvent.ACTION_UP:
                boolean tap = sameEditor() && within(event) && repeat.release();
                cancelTouch();
                if (tap) {
                    clickEditor = pressedEditor;
                    try { performClick(); } finally { clickEditor = -1; }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                cancelTouch();
                return true;
            default: return true;
        }
    }

    private boolean within(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        return x >= -slop && x < getWidth() + slop && y >= -slop && y < getHeight() + slop;
    }

    @Override protected void onDetachedFromWindow() { cancelTouch(); super.onDetachedFromWindow(); }
}
