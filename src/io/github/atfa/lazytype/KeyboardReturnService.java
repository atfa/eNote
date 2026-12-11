package io.github.atfa.lazytype;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.util.List;

public final class KeyboardReturnService extends AccessibilityService implements DisplayManager.DisplayListener {
    static final String TAG = "LazytypeReturn";
    private static final long OVERLAY_SWITCH_CONFIRM_MS = 3000;
    private long overlaySwitchDeadline;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = () -> evaluate(BorrowSession.NONE, BorrowSession.NONE);
    private final ContentObserver settings = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            updateOverlay();
            confirmOverlaySwitch();
            evaluate(BorrowSession.NONE, BorrowSession.NONE);
        }
    };
    private A11yLifecycle lifecycle;
    private DisplayManager displays;
    private boolean displayListening, settingsListening;
    private BorrowSession session;
    private FloatingControl overlay;
    private int displayId, appWindow;
    private DisplayState initialDisplay;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        if (Build.VERSION.SDK_INT < 30) return;
        lifecycle = A11yLifecycle.get(this);
        lifecycle.attached(this);
    }

    void activate() {
        if (getServiceInfo() == null) throw new IllegalStateException("No system connection");
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(this, main);
        displayListening = true;
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, settings);
        settingsListening = true;
        overlay = new FloatingControl(this);
        main.post(this::updateOverlay);
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS), false, settings);
    }

    boolean floatingAvailable() { return overlay != null; }

    void selectOwnKeyboardFromOverlay() {
        overlaySwitchDeadline = 0;
        String own = ImeSettings.ownId(this);
        boolean requested = false;
        if (!own.equals(ImeSettings.selected(this)) && ImeSettings.enabled(this, own)
                && lifecycle != null && lifecycle.stillAuthorized(this)) {
            try {
                requested = getSoftKeyboardController().switchToInputMethod(own);
            } catch (RuntimeException e) {
                Log.w(TAG, "overlay-switch-failed");
            }
        }
        if (!requested) {
            ImeSettings.manager(this).showInputMethodPicker();
            return;
        }
        // Confirm from the system selection, not just from the switch request's return value.
        overlaySwitchDeadline = SystemClock.uptimeMillis() + OVERLAY_SWITCH_CONFIRM_MS;
        updateOverlay();
        confirmOverlaySwitch();
    }

    private void confirmOverlaySwitch() {
        if (overlaySwitchDeadline == 0) return;
        if (SystemClock.uptimeMillis() >= overlaySwitchDeadline) {
            overlaySwitchDeadline = 0;
        } else if (ImeSettings.ownId(this).equals(ImeSettings.selected(this))) {
            overlaySwitchDeadline = 0;
            Toast.makeText(this, R.string.floating_switched, Toast.LENGTH_SHORT).show();
        }
    }

    void cancelOverlayGesture() {
        if (overlay != null) overlay.cancelGesture();
    }

    void voicePreview(CharSequence text) { if (overlay != null) overlay.voicePreview(text); }

    void polishState(int level) { if (overlay != null) overlay.polishState(level); }

    void busy(boolean value) { if (overlay != null) overlay.busy(value); }

    void voiceVolume(float level) { if (overlay != null) overlay.voiceVolume(level); }

    void voiceLive() { if (overlay != null) overlay.voiceLive(); }

    void voicePhase(VoicePreviewOverlay.Phase phase, float progress) {
        if (overlay != null) overlay.voicePhase(phase, progress);
    }

    void hideVoicePreview() { if (overlay != null) overlay.hideVoicePreview(); }

    void reloadOverlayQuickActions() { if (overlay != null) overlay.reloadQuickActions(); }

    void updateOverlay() {
        if (overlay == null) return;
        try { overlay.update(); }
        catch (RuntimeException e) { overlayFailed(); }
    }

    void overlayFailed() {
        Log.w(TAG, "overlay-failed-fallback-to-bar");
        closeOverlay();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.refreshMode();
    }

    private void closeOverlay() {
        overlaySwitchDeadline = 0;
        FloatingControl old = overlay;
        overlay = null;
        if (old == null) return;
        try { old.close(); }
        catch (RuntimeException e) { Log.w(TAG, "overlay-cleanup-failed"); }
    }

    boolean keyboardMayBeVisible(int id) {
        Windows current = readWindows(id);
        return current == null || current.ime != BorrowSession.NONE;
    }

    boolean beginBorrow(int originDisplay, String target, boolean fromOverlay) {
        if (!lifecycle.stillAuthorized(this)) return false;
        try {
            return begin(originDisplay, target, fromOverlay);
        } catch (RuntimeException e) {
            lifecycle.failed(this, "borrow-initialization-failed");
            return false;
        }
    }

    private boolean begin(int originDisplay, String target, boolean fromOverlay) {
        clear("superseded");
        String own = ImeSettings.ownId(this);
        DisplayState display = displayState(originDisplay);
        Windows windows = display == null ? null : readWindows(originDisplay);
        if (!own.equals(ImeSettings.selected(this)) || windows == null || (!windows.imeHasBounds && !fromOverlay)) {
            Log.i(TAG, "baseline-unavailable");
            return false;
        }
        if (fromOverlay && windows.ime == BorrowSession.NONE) Log.i(TAG, "overlay-baseline-without-ime");
        displayId = originDisplay;
        appWindow = windows.app;
        initialDisplay = display;
        session = new BorrowSession(own, target, windows.ime, SystemClock.uptimeMillis());
        Log.i(TAG, "borrow-started");
        schedule();
        return true;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        updateOverlay();
        if (session == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOWS_CHANGED
                || event.getEventTime() < session.startedAt) return;
        int changes = event.getWindowChanges();
        int added = (changes & AccessibilityEvent.WINDOWS_CHANGE_ADDED) != 0
                ? event.getWindowId() : BorrowSession.NONE;
        int removed = (changes & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0
                ? event.getWindowId() : BorrowSession.NONE;
        evaluate(added, removed);
    }

    private void evaluate(int added, int removed) {
        if (session == null || !lifecycle.stillAuthorized(this)) return;
        try {
            evaluateAuthorized(added, removed);
        } catch (RuntimeException e) {
            lifecycle.failed(this, "window-observation-failed");
        }
    }

    private void evaluateAuthorized(int added, int removed) {
        BorrowSession current = session;
        if (!initialDisplay.equals(displayState(displayId))) {
            clear("display-changed");
            return;
        }
        Windows windows = readWindows(displayId);
        if (windows == null || windows.app != appWindow || removed == appWindow) {
            clear("window-context-lost");
            return;
        }
        if (!ImeSettings.enabled(this, current.own) || !ImeSettings.enabled(this, current.target)) {
            clear("ime-disabled");
            return;
        }
        BorrowSession.Phase previous = current.phase;
        current.observe(SystemClock.uptimeMillis(), ImeSettings.selected(this), windows.ime,
                windows.imeHasBounds, added, removed);
        if (current.phase == BorrowSession.Phase.RETURN) {
            clear("confirmed-hidden"); // Consume before making a one-shot system request.
            if (!lifecycle.stillAuthorized(this)) return;
            try {
                boolean switched = getSoftKeyboardController().switchToInputMethod(current.own);
                Log.i(TAG, switched ? "return-accepted" : "return-rejected");
            } catch (IllegalArgumentException | SecurityException e) {
                Log.w(TAG, "return-failed");
            }
        } else if (current.phase == BorrowSession.Phase.STOPPED) {
            clear(current.stopReason);
        } else {
            if (current.phase != previous) Log.i(TAG, "phase=" + current.phase);
            schedule();
        }
    }

    private Windows readWindows(int id) {
        SparseArray<List<AccessibilityWindowInfo>> all = getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(id);
        int app = BorrowSession.NONE;
        int ime = BorrowSession.NONE;
        boolean imeHasBounds = false;
        try {
            if (windows == null) return null;
            Rect bounds = new Rect();
            for (AccessibilityWindowInfo window : windows) {
                if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    window.getBoundsInScreen(bounds);
                    if (ime != BorrowSession.NONE) return null;
                    ime = window.getId();
                    imeHasBounds = !bounds.isEmpty();
                } else if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        && window.isFocused() && !window.isInPictureInPictureMode()) {
                    if (app != BorrowSession.NONE) return null;
                    app = window.getId();
                }
            }
            return app == BorrowSession.NONE ? null : new Windows(app, ime, imeHasBounds);
        } finally {
            if (Build.VERSION.SDK_INT < 33) {
                for (int i = 0; i < all.size(); i++) {
                    for (AccessibilityWindowInfo window : all.valueAt(i)) window.recycle();
                }
            }
        }
    }

    private DisplayState displayState(int id) {
        Display display = displays.getDisplay(id);
        if (display == null || display.getState() != Display.STATE_ON) return null;
        Point size = new Point();
        display.getRealSize(size);
        return new DisplayState(display.getRotation(), size);
    }

    @Override public void onDisplayAdded(int id) { clear("display-added"); }
    @Override public void onDisplayRemoved(int id) { clear("display-removed"); }
    @Override public void onDisplayChanged(int id) {
        updateOverlay();
        if (session != null && id == displayId && !initialDisplay.equals(displayState(id))) {
            clear("display-changed");
        }
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        clear("configuration-changed");
        updateOverlay();
        super.onConfigurationChanged(configuration);
    }

    @Override public void onInterrupt() { clear("interrupted"); cancelOverlayGesture(); }

    @Override public boolean onUnbind(Intent intent) {
        if (lifecycle != null) lifecycle.detached(this, "system-unbound");
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        if (lifecycle != null) lifecycle.detached(this, "service-destroyed");
        super.onDestroy();
    }

    private void schedule() {
        main.removeCallbacks(tick);
        main.postAtTime(tick, session.nextCheck());
    }

    void clear(String reason) {
        main.removeCallbacks(tick);
        if (session != null) Log.i(TAG, "borrow-ended: " + reason);
        session = null;
        initialDisplay = null;
    }

    void deactivate(String cause) {
        clear(cause);
        closeOverlay();
        if (settingsListening) {
            settingsListening = false;
            getContentResolver().unregisterContentObserver(settings);
        }
        if (displayListening) {
            displayListening = false;
            displays.unregisterDisplayListener(this);
        }
        displays = null;
    }

    private static final class Windows {
        final int app, ime;
        final boolean imeHasBounds;
        Windows(int app, int ime, boolean imeHasBounds) {
            this.app = app;
            this.ime = ime;
            this.imeHasBounds = imeHasBounds;
        }
    }

    private static final class DisplayState {
        final int rotation;
        final Point size;
        DisplayState(int rotation, Point size) { this.rotation = rotation; this.size = size; }
        @Override public boolean equals(Object value) {
            if (!(value instanceof DisplayState)) return false;
            DisplayState other = (DisplayState) value;
            return rotation == other.rotation && size.equals(other.size);
        }
        @Override public int hashCode() { return 31 * size.hashCode() + rotation; }
    }
}
