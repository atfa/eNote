package io.github.atfa.lazytype;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Design tokens and builders for the hand-drawn surfaces (settings page, floating panel, pickers).
 * Colours live in {@code res/values/colors.xml}; radii and type scale live here so every screen agrees.
 */
final class Ui {
    static final int R_CARD = 20;
    static final int R_FIELD = 14;
    static final int R_CHIP = 999;

    private Ui() {}

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static int ink(Context context, int res) {
        return context.getColor(res);
    }

    /** Solid rounded rectangle, used for tiles, chips and toggle rows. */
    static GradientDrawable round(Context context, int fill, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, radiusDp));
        return drawable;
    }

    static GradientDrawable round(Context context, int fill, float radiusDp, int stroke, float strokeDp) {
        GradientDrawable drawable = round(context, fill, radiusDp);
        drawable.setStroke(Math.max(1, dp(context, strokeDp)), stroke);
        return drawable;
    }

    /** Diagonal brand gradient for primary surfaces (buttons, hero-adjacent marks). */
    static GradientDrawable gradient(Context context, int from, int to, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{from, to});
        drawable.setCornerRadius(dp(context, radiusDp));
        return drawable;
    }

    static Drawable ripple(Context context, GradientDrawable content, float radiusDp, int rippleColor) {
        return ripple(context, (Drawable) content, radiusDp, rippleColor);
    }

    /** 同一套涟漪，但内容可以是任意 drawable（列表行用一条发线做背景，不是圆角块）。 */
    static Drawable ripple(Context context, Drawable content, float radiusDp, int rippleColor) {
        GradientDrawable mask = round(context, Color.WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    static void tint(Drawable drawable, int color) {
        if (drawable != null) drawable.setTint(color);
    }

    /** Body/type scale in one call: size in sp, colour, and a comfortable CJK line height. */
    static void text(TextView view, float sizeSp, int color, float lineSpacing) {
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setLineSpacing(0f, lineSpacing);
        view.setIncludeFontPadding(false);
    }

    /** One keyboard key on the panel: same ripple, radius and glyph colour in both hosts. */
    static void panelKey(Button view) {
        view.setAllCaps(false);
        view.setMinWidth(0); view.setMinimumWidth(0);
        view.setMinHeight(0); view.setMinimumHeight(0);
        view.setPadding(0, 0, 0, 0);
        GradientDrawable mask = round(view.getContext(), Color.WHITE, 12);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55ffffff), null, mask));
        view.setBackgroundTintList(null);
        view.setGravity(Gravity.CENTER);
        view.setTextColor(0xFFF2FBF8);
        view.setStateListAnimator(null);
    }

    static void medium(TextView view) {
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    static void bold(TextView view) {
        view.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
    }

    static LinearLayout.LayoutParams lp(int width, int height, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.topMargin = topMargin;
        return params;
    }

    static LinearLayout.LayoutParams lp(int width, int height, int topMargin, int startMargin) {
        LinearLayout.LayoutParams params = lp(width, height, topMargin);
        params.setMarginStart(startMargin);
        return params;
    }
}
