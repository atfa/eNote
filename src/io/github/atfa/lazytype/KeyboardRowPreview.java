package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;

/**
 * A drawing of the letter keyboard's control row: one key per slot, showing the action it holds and
 * reporting the tapped slot, so a slot can be redesigned by pointing at the key instead of reading
 * "slot 4 of 10" down a list.
 *
 * <p>The keys are drawn the way the real row is: microphones carry the teal body, and the thinking
 * level paints the level it is on rather than the word STRENGTH. Holding a key puts it back to the
 * default, which is how a phone that arranged its slots long ago gets the current layout back
 * without clearing every slot one by one.
 */
final class KeyboardRowPreview extends ViewGroup {
    interface Listener {
        /** The user tapped this slot: open the picker for it. */
        void onSlot(int slot);
        /** The user held this slot: restore its default action. */
        void onDefault(int slot);
    }

    private final Button[] keys = new Button[LetterKeyboard.KB_SLOTS];
    private final Listener listener;
    private final int pad, gap, rowHeight;
    /** What is currently drawn, so a later measure can re-fit the glyphs to the real cell width. */
    private QuickAction[] shown = new QuickAction[LetterKeyboard.KB_SLOTS];
    private int cell;

    KeyboardRowPreview(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        pad = dp(context, 4);
        gap = dp(context, 3);
        rowHeight = dp(context, 46);
        setPadding(pad, pad, pad, pad);
        for (int slot = 0; slot < keys.length; slot++) {
            final int index = slot;
            Button key = new Button(context);
            key.setAllCaps(false);
            key.setMinWidth(0); key.setMinimumWidth(0);
            key.setMinHeight(0); key.setMinimumHeight(0);
            key.setPadding(0, 0, 0, 0);
            key.setGravity(Gravity.CENTER);
            key.setSingleLine(true);
            key.setStateListAnimator(null);
            key.setOnClickListener(view -> listener.onSlot(index));
            key.setOnLongClickListener(view -> { listener.onDefault(index); return true; });
            keys[slot] = key;
            addView(key);
        }
        // The drawing has to show something the moment it appears: an empty row of grey cells tells
        // the user nothing about the layout they are about to redesign.
        update();
    }

    /** Repaints from the stored slots, so the drawing is always what the keyboard will do. */
    void update() {
        QuickAction[] actions = new QuickAction[keys.length];
        for (int slot = 0; slot < actions.length; slot++) actions[slot] = ImeSettings.kbSlot(getContext(), slot);
        update(actions);
    }

    /** Repaints a known set of actions; used right after a pick so the drawing follows the finger. */
    void update(QuickAction[] actions) {
        shown = actions.clone();
        for (int slot = 0; slot < keys.length; slot++) {
            QuickAction action = actions[slot];
            boolean mic = action == QuickAction.MICROPHONE;
            keys[slot].setText(label(action));
            keys[slot].setTextColor(mic ? 0xFFE9FFF7 : contextColor(R.color.ink));
            keys[slot].setContentDescription(action.label);
            keys[slot].setBackground(mic ? micBody() : keyBody());
        }
        sizeKeys();
        requestLayout();
        invalidate();
    }

    /** Re-fits the glyphs; called once here and again whenever the cell width becomes known. */
    private void sizeKeys() {
        for (int slot = 0; slot < keys.length; slot++) {
            String text = shown[slot] == null ? "" : label(shown[slot]);
            keys[slot].setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize(text));
        }
    }

    /** The thinking-level key shows the level it is on; everything else shows its glyph. */
    private String label(QuickAction action) {
        if (action == QuickAction.STRENGTH) return QuickAction.strengthGlyph(ImeSettings.polishLevel(getContext()));
        return action.glyph.isEmpty() ? "空" : action.glyph;
    }

    /** Long words and CJK glyphs would overflow a one-tenth-width cell, so they shrink like the real keys do. */
    private float textSize(String text) {
        float width = cell > 0 ? cell : dp(getContext(), 32);
        float size = width * (text.length() >= 3 ? 0.3f : text.length() == 2 ? 0.38f : 0.46f);
        return Math.max(dp(getContext(), 10), Math.min(dp(getContext(), 19), size));
    }

    private GradientDrawable keyBody() {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(contextColor(R.color.surface));
        shape.setStroke(dp(getContext(), 1), contextColor(R.color.hairline));
        shape.setCornerRadius(dp(getContext(), 10));
        return shape;
    }

    private GradientDrawable micBody() {
        GradientDrawable shape = new GradientDrawable();
        shape.setColors(new int[]{0x472FD6A8, 0x1A2FD6A8});
        shape.setOrientation(GradientDrawable.Orientation.TL_BR);
        shape.setStroke(dp(getContext(), 1), 0x4D8FF0D0);
        shape.setCornerRadius(dp(getContext(), 10));
        return shape;
    }

    private int contextColor(int color) { return getContext().getResources().getColor(color); }

    private static int dp(Context context, int value) { return ImeSettings.dp(context, value); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (width <= 0) width = dp(getContext(), 320);
        setMeasuredDimension(width, rowHeight + 2 * pad);
        int content = Math.max(keys.length, width - 2 * pad - (keys.length - 1) * gap);
        int next = Math.max(1, content / keys.length);
        if (next != cell) { cell = next; sizeKeys(); }
        for (Button key : keys) {
            key.measure(MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int content = Math.max(1, getWidth() - 2 * pad - (keys.length - 1) * gap);
        int next = Math.max(1, content / keys.length);
        if (next != cell) { cell = next; sizeKeys(); }
        for (int slot = 0; slot < keys.length; slot++) {
            int x = pad + slot * (cell + gap);
            keys[slot].layout(x, pad, x + cell, pad + rowHeight);
        }
    }

}