package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;

/**
 * Miniature of the real overlay panel: eight equal columns, two rows, microphone over the middle two
 * columns of both rows. Tapping a key reports its slot so it can be remapped on the spot.
 */
final class PanelPreview extends ViewGroup {
    interface Listener {
        /** The user tapped this key: open the picker for it. */
        void onSlot(int slot);
        /** The user held this key: restore the default action for it. */
        void onDefault(int slot);
    }

    private static final int COLUMNS = 8;

    private final Button[] keys = new Button[QuickAction.COUNT];
    private final View mic;
    private final Listener listener;
    private final int pad, rowHeight;

    PanelPreview(Context context, QuickAction[] actions, Listener listener) {
        super(context);
        this.listener = listener;
        pad = ImeSettings.dp(context, 8);
        rowHeight = ImeSettings.dp(context, 44);
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xF20A1517, 0xF2122E28});
        background.setCornerRadius(ImeSettings.dp(context, 18));
        background.setStroke(ImeSettings.dp(context, 1), 0x26FFFFFF);
        setBackground(background);
        setPadding(pad, pad, pad, pad);

        for (int slot = 0; slot < keys.length; slot++) {
            int index = slot;
            Button key = new Button(context);
            key.setAllCaps(false);
            key.setTextSize(16);
            key.setMinWidth(0); key.setMinimumWidth(0);
            key.setMinHeight(0); key.setMinimumHeight(0);
            key.setPadding(0, 0, 0, 0);
            key.setGravity(Gravity.CENTER);
            key.setSingleLine(true);
            key.setTextColor(0xFFF2FBF8);
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(0x14ffffff);
            shape.setStroke(ImeSettings.dp(context, 1), 0x26ffffff);
            shape.setCornerRadius(ImeSettings.dp(context, 10));
            key.setBackground(shape);
            key.setStateListAnimator(null);
            // Every slot is remappable, including the two default corner actions.
            key.setOnClickListener(view -> listener.onSlot(index));
            key.setOnLongClickListener(view -> { listener.onDefault(index); return true; });
            keys[slot] = key;
            addView(key);
        }
        mic = new MicView(context);
        addView(mic);
        update(actions);
    }

    void update(QuickAction[] actions) {
        for (int slot = 0; slot < keys.length; slot++) {
            QuickAction action = actions[slot];
            keys[slot].setText(action == null ? ""
                    : action == QuickAction.STRENGTH
                            ? QuickAction.strengthGlyph(ImeSettings.polishLevel(getContext()))
                            : action.glyph);
            keys[slot].setContentDescription(action == null ? "" : action.label);
        }
        invalidate();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (width <= 0) width = ImeSettings.dp(getContext(), 320);
        setMeasuredDimension(width, 2 * rowHeight + 2 * pad);
        int content = Math.max(1, width - 2 * pad);
        int cell = Math.max(1, content / COLUMNS);
        int middle = Math.max(1, content - 6 * cell);
        for (Button key : keys) {
            key.measure(MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY));
        }
        mic.measure(MeasureSpec.makeMeasureSpec(middle, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(2 * rowHeight, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int content = Math.max(1, getWidth() - 2 * pad);
        int cell = Math.max(1, content / COLUMNS);
        int middle = Math.max(1, content - 6 * cell);
        for (int slot = 0; slot < keys.length; slot++) {
            int row = slot < QuickAction.TOP_COUNT ? 0 : 1;
            int x = pad + xOf(columnOf(slot), cell, middle);
            int y = pad + row * rowHeight;
            keys[slot].layout(x, y, x + cell, y + rowHeight);
        }
        int micX = pad + 3 * cell;
        mic.layout(micX, pad, micX + middle, pad + 2 * rowHeight);
    }

    /** Left starts at the third visible cell; the right three keys resume after the middle two columns. */
    private static int xOf(int column, int cell, int middle) {
        if (column <= 2) return column * cell;
        return 3 * cell + middle + (column - 5) * cell;
    }

    /** Column index in the eight-column grid for a slot, skipping the two microphone columns. */
    private static int columnOf(int slot) {
        int index = slot < QuickAction.TOP_COUNT ? slot : slot - QuickAction.TOP_COUNT;
        return index < 3 ? index : index + 2;
    }

    /** Draws the rounded microphone body with the mic glyph centred inside it. */
    private static final class MicView extends View {
        private final Drawable icon;
        private final GradientDrawable body = new GradientDrawable();

        MicView(Context context) {
            super(context);
            icon = context.getDrawable(R.drawable.ic_mic);
            if (icon != null) icon.setTint(0xFFE9FFF7);
            body.setCornerRadius(ImeSettings.dp(context, 16));
            body.setColors(new int[]{0x472FD6A8, 0x1A2FD6A8});
            body.setOrientation(GradientDrawable.Orientation.TL_BR);
            body.setStroke(ImeSettings.dp(context, 1), 0x4D8FF0D0);
            iconDp = ImeSettings.dp(context, 22);
        }

        private final int iconDp;

        @Override protected void onDraw(Canvas canvas) {
            body.setBounds(0, 0, getWidth(), getHeight());
            body.draw(canvas);
            if (icon == null) return;
            int size = Math.min(iconDp, Math.min(getWidth(), getHeight()));
            int left = (getWidth() - size) / 2, top = (getHeight() - size) / 2;
            icon.setBounds(left, top, left + size, top + size);
            icon.draw(canvas);
        }
    }
}
