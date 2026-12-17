/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The scheduled pass, and the restart after boot, update or a clock / time-zone change. */
public final class AlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        String reason = action == null ? "alarm" : action.substring(action.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        PendingResult pending = goAsync();
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                Engine.run(app, reason, Engine.Mode.NORMAL);
            } finally {
                pending.finish();
            }
        }, "LuxAdapt").start();
    }
}
