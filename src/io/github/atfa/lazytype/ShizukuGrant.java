package io.github.atfa.lazytype;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

import rikka.shizuku.Shizuku;

/** A foreground one-shot request; never holds a Shizuku service open after completion. */
final class ShizukuGrant implements ServiceConnection {
    interface Callback { void finished(boolean granted, String hint); }
    private static final String TAG = "LazytypeGrant";
    private static int nextRequestId = 100;
    private final int requestId = nextRequestId++;
    private final Context app;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finish("Shizuku 授权超时");
    private final Shizuku.OnRequestPermissionResultListener permission = (id, result) -> {
        if (id == requestId) main.post(() -> permissionResult(result));
    };
    private final Shizuku.OnBinderDeadListener dead = () -> main.post(() -> finish("Shizuku 已断开"));
    private Shizuku.UserServiceArgs args;
    private boolean active = true;
    private boolean dispatched;

    ShizukuGrant(Context context, Callback callback) {
        app = context.getApplicationContext();
        this.callback = callback;
    }

    void start() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11() || Shizuku.getVersion() < 13) {
                finish("请先启动 Shizuku 13 或更新版本，或使用 ADB 授权");
                return;
            }
            Shizuku.addBinderDeadListener(dead);
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bind();
            } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                finish("请在 Shizuku 中允许懒得敲，或使用 ADB 授权");
            } else {
                Shizuku.addRequestPermissionResultListener(permission);
                main.postDelayed(timeout, 45_000L);
                Shizuku.requestPermission(requestId);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "shizuku-start-failed: " + e.getClass().getSimpleName());
            finish("无法连接 Shizuku");
        }
    }

    private void permissionResult(int result) {
        if (!active) return;
        if (result == PackageManager.PERMISSION_GRANTED) bind();
        else finish("未获得 Shizuku 授权");
    }

    private void bind() {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 15_000L);
        try {
            args = new Shizuku.UserServiceArgs(new ComponentName(app, SecureSettingsGrantService.class))
                    .tag("lazytype-permission-grant").version(1).daemon(false).processNameSuffix("permission_grant");
            Shizuku.bindUserService(args, this);
        } catch (RuntimeException e) {
            Log.w(TAG, "shizuku-bind-failed: " + e.getClass().getSimpleName());
            finish("无法启动 Shizuku 授权服务");
        }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        main.post(() -> {
            if (!active || dispatched) return;
            dispatched = true;
            new Thread(() -> {
                String failure = requestGrant(binder) ? "未读到系统权限" : "系统未接受授予权限";
                main.post(() -> finish(failure));
            }, "lazytype-shizuku-grant").start();
        });
    }

    private static boolean requestGrant(IBinder binder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SecureSettingsGrantService.DESCRIPTOR);
            if (!binder.transact(SecureSettingsGrantService.GRANT, data, reply, 0)) return false;
            reply.readException();
            return reply.readInt() != 0;
        } catch (Exception e) {
            Log.w(TAG, "grant-rpc-failed: " + e.getClass().getSimpleName());
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        main.post(() -> finish("Shizuku 授权服务已断开"));
    }

    private void finish(String hint) {
        if (!active) return;
        cancel();
        boolean granted = StrongKeeperService.granted(app);
        Log.i(TAG, granted ? "permission-confirmed" : "permission-not-granted");
        callback.finished(granted, hint);
    }

    void cancel() {
        if (!active) return;
        active = false;
        main.removeCallbacks(timeout);
        Shizuku.removeRequestPermissionResultListener(permission);
        Shizuku.removeBinderDeadListener(dead);
        if (args != null) {
            try {
                Shizuku.unbindUserService(args, this, true);
            } catch (RuntimeException e) {
                Log.w(TAG, "shizuku-unbind-failed: " + e.getClass().getSimpleName());
            }
            args = null;
        }
    }
}
