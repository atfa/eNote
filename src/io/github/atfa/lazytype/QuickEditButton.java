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
    /** 长按接管：enabled 为真时不再连发，改为一次 hold（空格键长按说话用）。 */
    interface HoldGate { boolean enabled(); }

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
    /** 键面右上角的小角标（空格键长按说话时挂麦克风），由 {@link #badge} 画。 */
    private Drawable badge;
    private int badgeSize;
    /** 非空且 enabled() 为真时，长按不再连发而是调 holdKey()。 */
    private HoldGate holdGate;
    private Runnable holdStart, holdEnd, holdCancel;
    /** 上滑取消态的开关回调：true 进入取消态，false 滑回来恢复（用于红色预览与提示振动）。 */
    private java.util.function.Consumer<Boolean> holdArm;
    private boolean held;
    /** 长按期间的滑动跟踪：dy < 0 为向上，越过 cancelDistance 就进入取消态。 */
    private final int cancelDistance;
    private float downX, downY;
    private boolean holdArmed;
    private final Runnable holdKey = this::holdKey;

    QuickEditButton(Context context, Display display) {
        super(context);
        this.display = display;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        cancelDistance = ImeSettings.dp(context, 64);
        setOnClickListener(view -> {
            LazyIme ime = LazyIme.current();
            if (ime == null) return;
            if (action.typesText()) KeyFeedback.press(this);
            if (interceptor != null && interceptor.onAction(action)) return;
            ime.quickEdit(display, action, clickEditor);
        });
    }

    void setInterceptor(Interceptor next) { interceptor = next; }

    /** 长按接管：gate 为真时按下 420ms 后调 start，松手调 end；上滑过阈值则改为调 cancel。 */
    void setHoldAction(HoldGate gate, Runnable start, Runnable end, Runnable cancel,
                       java.util.function.Consumer<Boolean> arm) {
        holdGate = gate;
        holdStart = start;
        holdEnd = end;
        holdCancel = cancel;
        holdArm = arm;
    }

    /** 角标图标（传 null 摘掉）。重读开关后由调用方重设，不参与触摸。 */
    void setBadge(Drawable drawable) {
        badge = drawable;
        if (drawable != null) {
            drawable.setTint(0xFF8FF0D0);
            badgeSize = ImeSettings.dp(getContext(), 14);
        }
        invalidate();
    }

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
        setContentDescription(action.labelFor(ImeSettings.floating(getContext())));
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
        if (icon != null) {
            int size = Math.min(iconSize, Math.min(getWidth(), getHeight()));
            int left = (getWidth() - size) / 2, top = (getHeight() - size) / 2;
            icon.setBounds(left, top, left + size, top + size);
            icon.draw(canvas);
        }
        if (badge == null) return;
        /* 右上角：贴着键的右内边与上内边，不压到中间的字。 */
        int margin = ImeSettings.dp(getContext(), 6);
        int right = getWidth() - margin, top = margin;
        badge.setBounds(right - badgeSize, top, right, top + badgeSize);
        badge.draw(canvas);
    }

    void cancelTouch() {
        removeCallbacks(repeatKey);
        removeCallbacks(holdKey);
        held = false;
        holdArmed = false;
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
        if (!done) done = pressedIme.quickEdit(display, action, pressedEditor);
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
                held = false;
                holdArmed = false;
                downX = event.getRawX();
                downY = event.getRawY();
                setPressed(true);
                if (holdGate != null && holdStart != null && holdGate.enabled()) postDelayed(holdKey, QuickRepeat.INITIAL_MS);
                else if (action.repeats()) postDelayed(repeatKey, QuickRepeat.INITIAL_MS);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (held) {
                    trackHold(event);
                    return true;
                }
                if (!within(event)) cancelTouch();
                return true;
            case MotionEvent.ACTION_UP:
                boolean tap = sameEditor() && within(event) && !held && repeat.release();
                boolean voiceHeld = held;
                boolean cancelled = holdArmed;
                held = false;
                holdArmed = false;
                cancelTouch();
                if (voiceHeld) {
                    if (cancelled) {
                        if (holdCancel != null) holdCancel.run();
                    } else if (holdEnd != null) holdEnd.run();
                    return true;
                }
                if (tap) {
                    clickEditor = pressedEditor;
                    try { performClick(); } finally { clickEditor = -1; }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                /* 触摸被系统抢走（来电、手势导航）不能当作「松手写入」，要作废这一段。 */
                if (held && holdCancel != null) holdCancel.run();
                held = false;
                holdArmed = false;
                cancelTouch();
                return true;
            default: return true;
        }
    }

    /**
     * 长按期间的手指位移：上滑过 cancelDistance 进入取消态，滑回来则恢复。
     * 与麦克风键同一套手势语义，手指仍在键上时不取消触摸，只改状态。
     */
    private void trackHold(MotionEvent event) {
        float up = downY - event.getRawY();
        float sideways = Math.abs(event.getRawX() - downX);
        boolean next = up >= cancelDistance && up > sideways * 1.5f;
        if (next == holdArmed) return;
        holdArmed = next;
        if (holdArm != null) holdArm.accept(next);
    }

    private boolean within(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        return x >= -slop && x < getWidth() + slop && y >= -slop && y < getHeight() + slop;
    }

    /** 长按接管的那一次：只跑一次，不进入连发。 */
    private void holdKey() {
        if (!sameEditor() || !isShown() || holdGate == null || !holdGate.enabled()) { cancelTouch(); return; }
        held = true;
        removeCallbacks(repeatKey);
        if (holdStart != null) holdStart.run();
    }

    @Override protected void onDetachedFromWindow() { cancelTouch(); super.onDetachedFromWindow(); }
}
