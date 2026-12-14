package io.github.atfa.lazytype;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

/** Opt-in privileged guardian. It never holds the CPU awake or starts after our explicit stop. */
public final class StrongKeeperService extends Service {
    private static final String TAG = "LazytypeKeeper", CHANNEL = "strong_keeper";
    private static final String STOP = "io.github.atfa.lazytype.STOP_KEEPER";
    private static final int NOTIFICATION = 7;
    private static boolean running; // Main thread; service and UI use the same process.
    private final Handler main = new Handler(Looper.getMainLooper());
    private final KeeperPolicy policy = new KeeperPolicy();
    private final Runnable check = this::check;
    private final Runnable finishRebind = this::finishRebind;
    private final A11yLifecycle.Listener changed = (state, retries) -> schedule(0);
    private A11yLifecycle lifecycle;
    private ComponentName own;
    private boolean rebinding;

    static boolean granted(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean wanted(Context c) {
        return c.getSharedPreferences("keeper", MODE_PRIVATE).getBoolean("enabled", false);
    }

    static boolean running() { return running; }

    static boolean optIn(Context c) {
        return c.getSharedPreferences("keeper", MODE_PRIVATE).edit().putBoolean("enabled", true).commit();
    }

    static boolean ensureRunning(Context c) {
        return Build.VERSION.SDK_INT >= 30 && wanted(c) && granted(c) && (running || launch(c));
    }

    private static boolean launch(Context c) {
        try {
            return c.startForegroundService(new Intent(c, StrongKeeperService.class)) != null;
        } catch (RuntimeException e) {
            Log.w(TAG, "foreground-start-rejected: " + e.getClass().getSimpleName());
            return false;
        }
    }

    static void stop(Context c) {
        c.getSharedPreferences("keeper", MODE_PRIVATE).edit().putBoolean("enabled", false).apply();
        c.stopService(new Intent(c, StrongKeeperService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stop(this);
            return START_NOT_STICKY;
        }
        if (!allowed()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIFICATION, notification());
        } catch (RuntimeException e) {
            Log.w(TAG, "foreground-promotion-failed: " + e.getClass().getSimpleName());
            stopSelf();
            return START_NOT_STICKY;
        }
        if (lifecycle == null) {
            running = true;
            own = new ComponentName(this, KeyboardReturnService.class);
            lifecycle = A11yLifecycle.get(this);
            lifecycle.watch(changed);
            Log.i(TAG, intent == null ? "sticky-restart" : "keeper-started");
        }
        schedule(0);
        return START_STICKY;
    }

    private boolean allowed() {
        return Build.VERSION.SDK_INT >= 30 && wanted(this) && granted(this);
    }

    private void check() {
        if (!allowed()) {
            Log.i(TAG, "keeper-stopped-no-consent-or-grant");
            stopSelf();
            return;
        }
        if (rebinding) return;
        long interval = 60_000L;
        try {
            lifecycle.refresh();
            boolean enabled = listed() && globalOn();
            boolean ready = enabled && lifecycle.readyService() != null;
            if (!ready) interval = 5_000L;
            switch (policy.next(enabled, ready, SystemClock.uptimeMillis())) {
                case RESTORE:
                    update(true);
                    Log.i(TAG, "restore-requested");
                    break;
                case REBIND:
                    rebinding = true;
                    try {
                        update(false);
                        main.postDelayed(finishRebind, 1_000L);
                        Log.i(TAG, "rebind-started");
                    } catch (RuntimeException e) {
                        rebinding = false;
                        throw e;
                    }
                    break;
                default: break;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "keeper-check-failed: " + e.getClass().getSimpleName());
        }
        if (!rebinding) schedule(interval);
    }

    private void finishRebind() {
        rebinding = false;
        if (!allowed()) {
            stopSelf();
            return;
        }
        try {
            update(true);
            Log.i(TAG, "rebind-requested");
        } catch (RuntimeException e) {
            Log.w(TAG, "rebind-failed: " + e.getClass().getSimpleName());
        }
        schedule(5_000L);
    }

    private boolean listed() {
        return KeeperPolicy.listed(enabledList(), own.flattenToString(), own.flattenToShortString());
    }

    private String enabledList() {
        String value = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return value == null ? "" : value;
    }

    private boolean globalOn() {
        return Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 0;
    }

    private void update(boolean enable) {
        if (!allowed()) throw new SecurityException();
        // Re-read for each individual write, including after the asynchronous rebind gap.
        String before = enabledList();
        String after = KeeperPolicy.update(before, own.flattenToString(), own.flattenToShortString(), enable);
        if (!before.equals(after) && !Settings.Secure.putString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, after)) throw new IllegalStateException();
        if (enable && !globalOn() && !Settings.Secure.putInt(getContentResolver(),
                Settings.Secure.ACCESSIBILITY_ENABLED, 1)) throw new IllegalStateException();
    }

    private void schedule(long delay) {
        main.removeCallbacks(check);
        main.postDelayed(check, delay);
    }

    private Notification notification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "懒得敲无障碍自动恢复", NotificationManager.IMPORTANCE_LOW));
        int piFlags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_RECOVERY, true), piFlags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, StrongKeeperService.class).setAction(STOP), piFlags);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                .setColor(0xFF0F7A63)
                .setContentTitle("懒得敲 · 自动恢复无障碍")
                .setContentText("监测并恢复回切无障碍服务")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "停止自动恢复", stop).build()).build();
    }

    @Override public void onDestroy() {
        running = false;
        main.removeCallbacks(check);
        main.removeCallbacks(finishRebind);
        if (lifecycle != null) lifecycle.unwatch(changed);
        stopForeground(STOP_FOREGROUND_REMOVE);
        Log.i(TAG, "keeper-destroyed");
        super.onDestroy();
    }

    public static final class BootReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) && wanted(context) && granted(context)) {
                launch(context);
            }
        }
    }
}
