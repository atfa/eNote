package io.github.atfa.lazytype;

import android.Manifest;
import android.content.Context;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** One-shot Shizuku UserService. No generic shell, caller-provided package, or caller-provided command. */
public final class SecureSettingsGrantService extends Binder {
    static final String DESCRIPTOR = "io.github.atfa.lazytype.SecureSettingsGrant";
    static final int GRANT = IBinder.FIRST_CALL_TRANSACTION;
    private static final int DESTROY = 16_777_115; // Shizuku UserService cleanup transaction.
    private static final int PER_USER_RANGE = 100_000; // Android encodes the user in the UID.
    private final int ownerUid;
    private final String ownPackage;

    public SecureSettingsGrantService(Context context) {
        ownerUid = context.getApplicationInfo().uid;
        ownPackage = context.getPackageName();
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        int caller = Binder.getCallingUid();
        if (code == DESTROY) {
            if (caller != ownerUid && caller != Process.myUid() && caller != Process.SYSTEM_UID) {
                throw new SecurityException("Unexpected cleanup caller");
            }
            if (reply != null) reply.writeNoException();
            System.exit(0);
            return true;
        }
        if (code != GRANT) return super.onTransact(code, data, reply, flags);
        if (caller != ownerUid || reply == null) throw new SecurityException("Unexpected grant caller");
        data.enforceInterface(DESCRIPTOR);
        reply.writeNoException();
        reply.writeInt(grant() ? 1 : 0);
        return true;
    }

    private boolean grant() {
        java.lang.Process command = null;
        try {
            command = new ProcessBuilder("/system/bin/pm", "grant", "--user",
                    Integer.toString(ownerUid / PER_USER_RANGE), ownPackage, Manifest.permission.WRITE_SECURE_SETTINGS)
                    .redirectErrorStream(true).redirectOutput(new File("/dev/null")).start();
            return command.waitFor(5, TimeUnit.SECONDS) && command.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (command != null && command.isAlive()) command.destroyForcibly();
        }
    }
}
