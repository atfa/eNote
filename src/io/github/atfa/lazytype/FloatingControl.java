package io.github.atfa.lazytype;

import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * One tightly sized accessibility window; no fullscreen touch interception.
 * Expanded it is a plain rounded rectangle on an 8x2 grid: six keys left, six keys right,
 * and the microphone spanning the middle two columns of both rows.
 */
final class FloatingControl {
    private static final int PAD_DP = 10, KEY_DP = 40, MIC_INSET_DP = 8, GRAB_DP = 18;

    private final KeyboardReturnService service;
    private final WindowManager windows;
    private final VoicePreviewOverlay preview;
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { service.updateOverlay(); }
    };
    private FloatingPanelView panel;
    private LinearLayout topRow, bottomRow;
    private VoiceGestureButton button;
    private BrandMark brand;
    private View keyboardBadge;
    private GradientDrawable keyboardBadgeBackground;
    private final QuickEditButton[] quick = new QuickEditButton[QuickAction.COUNT];
    private final QuickAction[] configured = new QuickAction[QuickAction.COUNT];
    private GradientDrawable background;
    private WindowManager.LayoutParams params;
    private ValueAnimator animator;
    private boolean expanded, attached;
    private float expansion;
    private int lastWidth, lastHeight, capsuleWidth, cellWidth, middleWidth, micWidth, micHeight, rowHeight;
    /** Screen-height fraction shared by the dot and the panel; only the user's vertical drag changes it. */
    private float centerFraction;
    private float dragStartFraction, dragStartY;
    private boolean dragging;
    private Point dragSize;

    FloatingControl(KeyboardReturnService service) {
        this.service = service;
        windows = service.getSystemService(WindowManager.class);
        preview = new VoicePreviewOverlay(service, windows);
        centerFraction = ImeSettings.panelCenter(service);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        service.registerReceiver(screen, filter);
    }
    void close() {
        try { remove(); }
        finally { hideVoicePreview(); service.unregisterReceiver(screen); }
    }

    void cancelGesture() {
        if (button != null) button.reset();
        hideVoicePreview();
        for (QuickEditButton item : quick) if (item != null) item.cancelTouch();
    }

    void reloadQuickActions() {
        for (int i = 0; i < quick.length; i++) {
            if (quick[i] == null) continue;
            configured[i] = ImeSettings.quickAction(service, i);
            quick[i].configure(configured[i]);
        }
        layoutQuickActions();
    }

    void voicePreview(CharSequence text) { preview.transcript(text); }

    void busy(boolean value) { if (button != null) button.setBusy(value); }

    /** The mic carries the polish level as three dots; changing it must not rebuild the whole overlay. */
    void polishState(int level) {
        if (button != null) button.setPolishState(level);
    }

    /** First audible sound of a capture: reveal the preview in the wording the button is currently using. */
    void voiceLive() {
        if (expanded && panel != null && button != null) showVoicePreview(button.activePhase(), 0f);
        else showCenteredPreview(VoicePreviewOverlay.Phase.RECORDING, 0f);
    }

    void voiceVolume(float level) { preview.volume(level); }

    void voicePhase(VoicePreviewOverlay.Phase phase, float progress) {
        if (expanded && panel != null) showVoicePreview(phase, progress);
        else showCenteredPreview(phase, progress);
    }

    /** Bottom mode: the transcript card floats at the screen centre, independent of the panel. */
    private void showCenteredPreview(VoicePreviewOverlay.Phase phase, float progress) {
        try {
            preview.showCentered(phase);
            preview.progress(progress);
        } catch (RuntimeException e) {
            Log.w(KeyboardReturnService.TAG, "voice-preview-unavailable");
            hideVoicePreview();
        }
    }

    void hideVoicePreview() {
        try { preview.hide(); }
        catch (RuntimeException e) { Log.w(KeyboardReturnService.TAG, "voice-preview-hide-failed"); }
    }

    private void showVoicePreview(VoicePreviewOverlay.Phase phase, float progress) {
        if (button == null || panel == null || !expanded) return;
        try {
            preview.show(phase, panel == null ? button : panel);
            preview.progress(progress);
        } catch (RuntimeException e) {
            Log.w(KeyboardReturnService.TAG, "voice-preview-unavailable");
            hideVoicePreview();
        }
    }

    private void remove() {
        if (panel == null) return;
        hideVoicePreview();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.cancelVoice();
        if (animator != null) { animator.cancel(); animator = null; }
        if (panel != null) {
            if (attached) windows.removeViewImmediate(panel);
            attached = false; panel = null; topRow = null; bottomRow = null;
            button = null; background = null; capsuleWidth = 0; brand = null;
            keyboardBadge = null; keyboardBadgeBackground = null;
            java.util.Arrays.fill(quick, null);
        }
    }
    void update() {
        PowerManager power = service.getSystemService(PowerManager.class);
        KeyguardManager keyguard = service.getSystemService(KeyguardManager.class);
        // Bottom mode never had a floating panel; removing it here used to cancel the IME's capture on
        // every accessibility event, which is why the microphone appeared dead in that mode.
        if (!ImeSettings.floating(service)) { remove(); return; }
        if (!power.isInteractive() || keyguard.isKeyguardLocked()) { remove(); return; }
        Display display = windows.getDefaultDisplay();
        Point size = new Point(); display.getRealSize(size);
        boolean ownSelected = ImeSettings.ownId(service).equals(ImeSettings.selected(service));
        if (!ownSelected && service.keyboardMayBeVisible(display.getDisplayId())) { remove(); return; }
        LazyIme ime = LazyIme.current();
        boolean next = ime != null && ime.activeOn(display);
        if (panel == null) {
            build(display);
            expanded = next;
            reloadQuickActions();
            params = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            updateKeyboardBadge(ownSelected, next);
            button.setInputActions(next);
            if (ime != null) button.setPolishState(ime.polishState());
            setGeometry(size, next ? 1f : 0f);
            windows.addView(panel, params);
            attached = true;
            expanded = next; lastWidth = size.x; lastHeight = size.y;
            return;
        }
        // A system keyboard change can leave the panel collapsed at exactly the same size.
        updateKeyboardBadge(ownSelected, next);
        if (next == expanded && lastWidth == size.x && lastHeight == size.y) return;
        boolean old = expanded;
        expanded = next; lastWidth = size.x; lastHeight = size.y;
        cancelGesture();
        button.setInputActions(next);
        if (ime != null) button.setPolishState(ime.polishState());
        if (animator != null) animator.cancel();
        float target = next ? 1f : 0f;
        if (old == next) { setGeometry(size, target); windows.updateViewLayout(panel, params); return; }
        animator = ValueAnimator.ofFloat(expansion, target);
        animator.setDuration(220);
        animator.addUpdateListener(a -> {
            if (panel == null) return;
            try {
                setGeometry(size, (Float) a.getAnimatedValue());
                windows.updateViewLayout(panel, params);
            } catch (RuntimeException e) {
                service.overlayFailed();
            }
        });
        animator.start();
    }

    private void build(Display display) {
        panel = new FloatingPanelView(service, GRAB_DP);
        background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xF20A1517, 0xF2122E28});
        background.setStroke(ImeSettings.dp(service, 1), 0x26FFFFFF);
        panel.setBackground(background);
        int pad = ImeSettings.dp(service, PAD_DP);
        panel.setPadding(pad, pad, pad, pad);

        GestureButton.Actions actions = new GestureButton.Actions() {
            public void write() { }
            public void borrow() { LazyIme current = LazyIme.current(); if (current != null) current.borrowFromOverlay(display); }
            public void pick() { insertSpace(display); }
        };
        button = new VoiceGestureButton(service, actions, new VoiceGestureButton.VoiceActions() {
            public boolean start(boolean prompt) { LazyIme current = LazyIme.current(); return current != null && current.startVoiceFromOverlay(display, prompt); }
            public void stop() {
                LazyIme current = LazyIme.current();
                if (current == null || !current.stopVoice()) hideVoicePreview();
            }
            public void cancel() { LazyIme current = LazyIme.current(); if (current != null) current.cancelVoice(); }
            public boolean heard() { LazyIme current = LazyIme.current(); return current != null && current.voiceHeard(); }
            public boolean active() { LazyIme current = LazyIme.current(); return current != null && current.voiceActive(); }
            public void borrow() { LazyIme current = LazyIme.current(); if (current != null) current.borrowFromOverlay(display); }
            public void feedback(VoicePreviewOverlay.Phase phase, float progress) { showVoicePreview(phase, progress); }
            public void dismissFeedback() { hideVoicePreview(); }
        });
        button.setPadding(0, 0, 0, 0);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(0); button.setMinimumWidth(0);
        button.setMinHeight(0); button.setMinimumHeight(0);
        VoiceGestureButton.styleMic(button, 18);
        panel.addView(button, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));

        LinearLayout grid = new LinearLayout(service);
        grid.setOrientation(LinearLayout.VERTICAL);
        topRow = new LinearLayout(service);
        bottomRow = new LinearLayout(service);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < quick.length; i++) {
            QuickEditButton item = quick[i] = new QuickEditButton(service, display);
            Ui.panelKey(item);
            item.setTextSize(19);
            item.setVisibility(View.GONE);
        }
        grid.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
        grid.addView(bottomRow, new LinearLayout.LayoutParams(-1, -2));
        panel.addView(grid, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        panel.setOnTouchListener(this::onPanelTouch);
        // Collapsed dot: the mic is clipped out of the 32dp circle, so the dot itself takes the tap.
        panel.setOnClickListener(view -> {
            if (!expanded) service.selectOwnKeyboardFromOverlay();
        });
        // Bare brand bars over the collapsed dot; invisible (alpha 0) once the panel opens.
        brand = new BrandMark(service, false);
        brand.setAlpha(0f);
        panel.addView(brand, new FrameLayout.LayoutParams(-1, -1));
        keyboardBadge = new View(service);
        keyboardBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        keyboardBadgeBackground = new GradientDrawable();
        keyboardBadgeBackground.setShape(GradientDrawable.OVAL);
        keyboardBadgeBackground.setStroke(ImeSettings.dp(service, 1), 0xFF101D1C);
        keyboardBadge.setBackground(keyboardBadgeBackground);
        int badgeSize = ImeSettings.dp(service, 8);
        FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(badgeSize, badgeSize,
                Gravity.TOP | Gravity.RIGHT);
        badge.topMargin = badge.rightMargin = ImeSettings.dp(service, 4);
        panel.addView(keyboardBadge, badge);
        rebuildRows();
    }

    private void updateKeyboardBadge(boolean ownSelected, boolean expanded) {
        int color = ownSelected ? 0xFF52E49E : 0xFFFF6868;
        ColorStateList previous = keyboardBadgeBackground.getColor();
        if (previous == null || previous.getDefaultColor() != color) keyboardBadgeBackground.setColor(color);
        CharSequence label = expanded ? null : service.getText(ownSelected
                ? R.string.floating_own_keyboard : R.string.floating_other_keyboard);
        if (!android.text.TextUtils.equals(label, panel.getContentDescription())) {
            panel.setContentDescription(label);
        }
    }

    private void insertSpace(Display display) {
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.quickEdit(display, QuickAction.SPACE, -1);
    }

    /** Eight equal columns; the middle two are the microphone, so both rows keep the same key width. */
    private void rebuildRows() {
        int pad = ImeSettings.dp(service, PAD_DP);
        int content = Math.max(1, capsuleWidth - 2 * pad);
        cellWidth = Math.max(1, content / 8);
        middleWidth = Math.max(1, content - 6 * cellWidth);
        rowHeight = ImeSettings.dp(service, KEY_DP);
        int inset = ImeSettings.dp(service, MIC_INSET_DP);
        micWidth = Math.max(1, middleWidth - inset);
        micHeight = Math.max(1, 2 * rowHeight - inset);

        View mic = panel.getChildAt(0);
        FrameLayout.LayoutParams micParams = new FrameLayout.LayoutParams(micWidth, micHeight, Gravity.CENTER);
        mic.setLayoutParams(micParams);
        // Both rows are pinned to the same height so no key can stretch its row.
        for (LinearLayout row : new LinearLayout[]{topRow, bottomRow}) {
            ViewGroup.LayoutParams lp = row.getLayoutParams();
            lp.height = rowHeight;
            row.setLayoutParams(lp);
        }

        topRow.removeAllViews();
        bottomRow.removeAllViews();
        for (int i = 0; i < 6; i++) {
            if (i == 3) {
                topRow.addView(spacer(middleWidth), middleWidth, 1);
                bottomRow.addView(spacer(middleWidth), middleWidth, 1);
            }
            topRow.addView(quick[i], cellWidth, rowHeight);
            bottomRow.addView(quick[i + 6], cellWidth, rowHeight);
        }
    }

    private View spacer(int width) {
        View view = new View(service);
        view.setLayoutParams(new LinearLayout.LayoutParams(width, 1));
        return view;
    }

    private void setGeometry(Point size, float fraction) {
        expansion = fraction;
        int dot = ImeSettings.dp(service, 32);
        int capsule = Math.min(ImeSettings.dp(service, 360), Math.max(dot, size.x - ImeSettings.dp(service, 32)));
        int height = panelHeight();
        if (capsule != capsuleWidth) {
            capsuleWidth = capsule;
            rebuildRows();
        }
        // Only the vertical fraction is user state; x is always derived from the screen width.
        centerFraction = PanelAnchor.clamp(centerFraction, size.y, height, ImeSettings.dp(service, 24));
        int edgeX = ImeSettings.dp(service, 12), centerX = (size.x - capsule) / 2;
        int dotTop = PanelAnchor.dotTop(centerFraction, size.y, dot);
        int panelTop = PanelAnchor.panelTop(centerFraction, size.y, height);
        params.width = Math.round(dot + (capsule - dot) * fraction);
        params.height = Math.round(dot + (height - dot) * fraction);
        params.x = Math.round(edgeX + (centerX - edgeX) * fraction);
        params.y = Math.round(dotTop + (panelTop - dotTop) * fraction);
        background.setCornerRadius(Math.min(ImeSettings.dp(service, 22), Math.min(params.width, params.height) / 2f));
        // Top padding is the reserved grab strip; it collapses with the panel so the dot is a full circle.
        int side = Math.round(ImeSettings.dp(service, PAD_DP) * fraction);
        int top = Math.round(ImeSettings.dp(service, GRAB_DP) * fraction);
        if (panel.getPaddingLeft() != side || panel.getPaddingTop() != top) {
            panel.setPadding(side, top, side, side);
        }
        panel.gripAlpha(fraction);
        panel.grabAll(fraction < .5f);
        float collapsedAlpha = Math.max(0f, 1f - fraction * 1.6f);
        if (brand != null) brand.setAlpha(collapsedAlpha);
        keyboardBadge.setAlpha(collapsedAlpha);
        button.setAlpha(fraction);
        boolean wide = fraction > .5f;
        button.setVisibility(wide ? View.VISIBLE : View.INVISIBLE);
        topRow.setAlpha(fraction > .5f ? 1f : fraction);
        panel.setAlpha(.88f + .12f * fraction);
        layoutQuickActions();
    }

    private int panelHeight() {
        return 2 * rowHeight + ImeSettings.dp(service, PAD_DP) + ImeSettings.dp(service, GRAB_DP);
    }

    /**
     * Vertical drag handle: the whole dot when collapsed, the strip above/below the keys when expanded.
     * The horizontal position is never taken from the gesture, so the panel cannot be moved sideways.
     */
    private boolean onPanelTouch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (animator != null && animator.isRunning()) return false;
                // Only the reserved top strip drags; the keys and mic below keep their own gestures.
                if (expanded && event.getY() >= ImeSettings.dp(service, GRAB_DP)) return false;
                dragStartY = event.getRawY();
                dragStartFraction = centerFraction;
                dragging = false;
                dragSize = new Point();
                windows.getDefaultDisplay().getRealSize(dragSize);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragSize == null) return false;
                float dy = event.getRawY() - dragStartY;
                if (!dragging) {
                    if (Math.abs(dy) < ImeSettings.dp(service, 5)) return true;
                    dragging = true;
                    cancelGesture();
                }
                centerFraction = PanelAnchor.clamp(dragStartFraction + dy / dragSize.y,
                        dragSize.y, panelHeight(), ImeSettings.dp(service, 24));
                setGeometry(dragSize, expansion);
                try {
                    windows.updateViewLayout(panel, params);
                } catch (RuntimeException e) {
                    service.overlayFailed();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean moved = dragging;
                dragging = false;
                dragSize = null;
                if (moved) {
                    ImeSettings.setPanelCenter(service, centerFraction);
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    view.performClick();
                }
                return true;
            }
            default:
                return false;
        }
    }

    private void layoutQuickActions() {
        boolean show = expanded && expansion >= .9f;
        for (int i = 0; i < quick.length; i++) {
            QuickEditButton item = quick[i];
            if (item == null) continue;
            int visibility = !show ? View.GONE
                    : configured[i] == QuickAction.HIDDEN ? View.INVISIBLE : View.VISIBLE;
            item.setVisibility(visibility);
        }
    }

}
