package io.github.atfa.lazytype;

import android.content.ComponentName;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/** Owns readiness, not Android's binding or the user's system authorization. Main thread only. */
final class A11yLifecycle {
    static final String TAG = "LazytypeA11y";
    enum State { UNSUPPORTED, UNKNOWN, OFF, WAIT_SYSTEM, UNBOUND, INITIALIZING, RETRY, FAILED, READY }
    private enum Authorization { UNKNOWN, OFF, ON }
    interface Listener { void changed(State state, int retries); }

    private static A11yLifecycle instance;

    static A11yLifecycle get(Context context) {
        if (instance == null) instance = new A11yLifecycle(context.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final ComponentName own;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Listener> listeners = new LinkedHashSet<>();
    private final RecoveryBackoff backoff = new RecoveryBackoff();
    private Authorization authorization = Authorization.UNKNOWN;
    private State state = Build.VERSION.SDK_INT < 30 ? State.UNSUPPORTED : State.UNKNOWN;
    private KeyboardReturnService bound;
    private boolean observing;
    private long readySince;

    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private final Runnable retry = () -> {
        if (refreshAuthorization() && bound != null && state == State.RETRY) initialize();
    };
    private final Runnable bindingGrace = () -> {
        if (!listeners.isEmpty() && bound == null && refreshAuthorization()) publish(State.UNBOUND);
    };

    private A11yLifecycle(Context app) {
        this.app = app;
        own = new ComponentName(app, KeyboardReturnService.class);
    }

    void watch(Listener listener) {
        listeners.add(listener);
        updateObserver();
        refresh();
        listener.changed(state, backoff.attempts());
    }

    void unwatch(Listener listener) {
        listeners.remove(listener);
        if (listeners.isEmpty()) main.removeCallbacks(bindingGrace);
        updateObserver();
    }

    void attached(KeyboardReturnService owner) {
        if (bound != null) bound.deactivate("connection-replaced");
        main.removeCallbacks(retry);
        main.removeCallbacks(bindingGrace);
        bound = owner;
        backoff.reset();
        updateObserver();
        Log.i(TAG, "system-connected");
        if (refreshAuthorization()) initialize();
    }

    void detached(KeyboardReturnService owner, String cause) {
        owner.deactivate(cause);
        if (bound != owner) return;
        bound = null;
        backoff.reset();
        main.removeCallbacks(retry);
        Log.i(TAG, cause);
        refresh();
        updateObserver();
    }

    KeyboardReturnService readyService() {
        return state == State.READY && stillAuthorized(bound) ? bound : null;
    }

    boolean stillAuthorized(KeyboardReturnService owner) {
        return owner != null && bound == owner && state == State.READY && refreshAuthorization();
    }

    void failed(KeyboardReturnService owner, String cause) {
        if (bound != owner) return;
        long healthyFor = state == State.READY ? SystemClock.uptimeMillis() - readySince : 0;
        owner.deactivate(cause);
        Log.w(TAG, cause);
        if (!refreshAuthorization()) return;
        long delay = backoff.afterFailure(healthyFor);
        main.removeCallbacks(retry);
        if (delay == RecoveryBackoff.EXHAUSTED) publish(State.FAILED);
        else {
            publish(State.RETRY);
            main.postDelayed(retry, delay);
        }
    }

    /** 当前状态，只读。设置页要显示「回切服务是否可用」时用。 */
    State currentState() { return state; }

    /**
     * 用户按「重新拉起」时用：清掉退避计数与挂着的重试回调，立刻重新判断授权并尝试初始化。
     *
     * 为什么需要它：失败后 {@link RecoveryBackoff} 会按 1s/2s/4s/8s 退避，四次用完进入
     * FAILED 就不再自己动。用户此刻点开关的意图是「现在马上试」，不该等退避、也不该
     * 因为预算用完就永远不动。所以这里把预算重置，把状态机从 FAILED/RETRY 拉回可重试。
     */
    void revive() {
        backoff.reset();
        main.removeCallbacks(retry);
        main.removeCallbacks(bindingGrace);
        if (state == State.FAILED || state == State.RETRY) {
            publish(State.UNBOUND);
        }
        refresh();
        // refresh() 在 bound == null 时只会走到 WAIT_SYSTEM；再给一次初始化机会。
        if (bound != null && state != State.READY) initialize();
    }

    void refresh() {
        if (Build.VERSION.SDK_INT < 30 || !refreshAuthorization()) return;
        if (bound != null) {
            if (state == State.OFF || state == State.UNKNOWN || state == State.WAIT_SYSTEM || state == State.UNBOUND) {
                initialize();
            }
        } else if (state != State.UNBOUND) {
            publish(State.WAIT_SYSTEM);
            if (!listeners.isEmpty() && !main.hasCallbacks(bindingGrace)) main.postDelayed(bindingGrace, 5_000L);
        }
    }

    private boolean refreshAuthorization() {
        Authorization next = readAuthorization();
        if (authorization != next) {
            authorization = next;
            backoff.reset();
        }
        if (next == Authorization.ON) return true;
        main.removeCallbacks(retry);
        main.removeCallbacks(bindingGrace);
        if (bound != null) bound.deactivate(next == Authorization.OFF ? "authorization-off" : "authorization-unknown");
        publish(next == Authorization.OFF ? State.OFF : State.UNKNOWN);
        return false;
    }

    private Authorization readAuthorization() {
        // Read-only, per service, in the current user. Never retains the list or writes secure settings.
        try {
            if (Settings.Secure.getInt(app.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 0) {
                return Authorization.OFF;
            }
            String enabled = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                for (String item : enabled.split(":")) {
                    if (own.equals(ComponentName.unflattenFromString(item))) return Authorization.ON;
                }
            }
            return Authorization.OFF;
        } catch (RuntimeException e) {
            return Authorization.UNKNOWN;
        }
    }

    private void initialize() {
        KeyboardReturnService owner = bound;
        if (owner == null) return;
        publish(State.INITIALIZING);
        try {
            owner.activate();
        } catch (RuntimeException e) {
            failed(owner, "local-initialization-failed");
            return;
        }
        readySince = SystemClock.uptimeMillis();
        publish(State.READY);
    }

    private void updateObserver() {
        if (Build.VERSION.SDK_INT < 30) return;
        boolean need = bound != null || !listeners.isEmpty();
        if (need == observing) return;
        if (!need) {
            app.getContentResolver().unregisterContentObserver(observer);
            observing = false;
            return;
        }
        try {
            app.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, observer);
            app.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer);
            observing = true;
        } catch (RuntimeException e) {
            app.getContentResolver().unregisterContentObserver(observer);
            Log.w(TAG, "authorization-observer-unavailable");
        }
    }

    private void publish(State next) {
        if (next == state) return;
        state = next;
        Log.i(TAG, "state=" + next + " retries=" + backoff.attempts());
        for (Listener listener : new ArrayList<>(listeners)) listener.changed(next, backoff.attempts());
    }
}
