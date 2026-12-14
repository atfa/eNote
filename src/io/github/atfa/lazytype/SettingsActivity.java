package io.github.atfa.lazytype;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

/**
 * 系统的「键盘设置」齿轮与键盘上的「设置」键都落到本页，它只做两件事：
 * 没有 {@link #EXTRA_RECOVERY} 时转给 app 里的键盘设置（{@link KeyboardSettings#open}）并结束；
 * 带 EXTRA_RECOVERY 时留在原生，因为「自动恢复无障碍」要接 Shizuku 的授权回调与系统对话框，
 * WebView 里做不到。
 */
public final class SettingsActivity extends Activity {
    /** 直达「自动恢复无障碍」的交互流程。 */
    static final String EXTRA_RECOVERY = "io.github.atfa.lazytype.RECOVERY";
    private static final int REQ_NOTIFICATION = 1;

    private ShizukuGrant grantAttempt;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null && getIntent() != null && getIntent().getBooleanExtra(EXTRA_RECOVERY, false)) {
            manageRecovery();
            return;
        }
        KeyboardSettings.open(this);
        finish();
    }

    @Override protected void onDestroy() {
        if (grantAttempt != null) {
            grantAttempt.cancel();
            grantAttempt = null;
        }
        super.onDestroy();
    }

    private void manageRecovery() {
        if (StrongKeeperService.wanted(this)) {
            AlertDialog.Builder options = new AlertDialog.Builder(this).setTitle("自动恢复无障碍")
                    .setNegativeButton("关闭自动恢复", (dialog, which) -> stopRecovery());
            if (grantAttempt != null) options.setMessage("正在等待 Shizuku 授权");
            else if (!StrongKeeperService.granted(this)) {
                options.setMessage("尚未获得系统设置权限")
                        .setPositiveButton("重新授权", (dialog, which) -> authorizeRecovery());
            } else if (!StrongKeeperService.running()) {
                options.setMessage("系统尚未启动恢复服务")
                        .setPositiveButton("重试", (dialog, which) -> startRecovery());
            } else options.setMessage("恢复服务正在运行。想关闭系统无障碍时，请先关闭自动恢复。");
            show(options);
            return;
        }
        show(new AlertDialog.Builder(this).setTitle("开启自动恢复无障碍？")
                .setMessage("授权后可重新开启被关闭的回切服务，或重绑连接异常的服务。系统无法区分手动关闭和自动关闭；想关闭回切时，请先关闭本功能。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开启", (dialog, which) -> {
                    if (StrongKeeperService.optIn(this)) authorizeRecovery();
                }));
    }

    private void show(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(closed -> finish());
        dialog.show();
    }

    private void authorizeRecovery() {
        if (StrongKeeperService.granted(this)) {
            startRecovery();
            return;
        }
        grantAttempt = new ShizukuGrant(this, (granted, hint) -> {
            grantAttempt = null;
            if (!StrongKeeperService.wanted(this) || isFinishing() || isDestroyed()) return;
            if (granted) startRecovery();
            else showAdbFallback(hint);
        });
        grantAttempt.start();
    }

    private void showAdbFallback(String hint) {
        new AlertDialog.Builder(this).setTitle("使用 ADB 授权")
                .setMessage(hint + "。\n\n在已授权的 ADB 中执行以下命令。完成后返回此页面，自动恢复就会启动：\n\nadb shell pm grant "
                        + getPackageName() + " android.permission.WRITE_SECURE_SETTINGS")
                .setNegativeButton("关闭自动恢复", (dialog, which) -> stopRecovery())
                .setPositiveButton("知道了", (dialog, which) -> finish()).show();
    }

    private void startRecovery() {
        if (StrongKeeperService.ensureRunning(this)) {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
            }
            // Foreground service startup is asynchronous; report it after the system settles.
            getWindow().getDecorView().postDelayed(this::finish, 500L);
        } else toast("系统未接受启动请求");
    }

    private void stopRecovery() {
        if (grantAttempt != null) {
            grantAttempt.cancel();
            grantAttempt = null;
        }
        StrongKeeperService.stop(this);
        finish();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
