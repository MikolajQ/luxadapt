/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

/**
 * Runs the su call of {@link RootGrant} in a process of its own (":root" in the manifest) that lives
 * only as long as the call. KernelSU and APatch decide when a process starts whether it may see su:
 * an app enabled in their manager while it is already running stays without root until it is
 * restarted. A new process for every attempt saves the user from having to force-stop the app.
 */
public final class RootService extends Service {

    static final int GRANT = IBinder.FIRST_CALL_TRANSACTION;

    private final Binder binder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code != GRANT) return super.onTransact(code, data, reply, flags);
            String result = RootGrant.exec("su",
                    RootGrant.script(getPackageName(), RootGrant.userId()), RootGrant.TIMEOUT_MS);
            if (reply != null) reply.writeString(result);
            return true;
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Process.killProcess(Process.myPid()); // the next attempt must not reuse this process
    }
}
