/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * Lets the app work without ever being opened again. Android defers the alarms of apps nobody opens
 * (App Standby; a never opened app waits forever) and after some months stops them altogether
 * (hibernation). Being exempt from battery optimization ends the first, "manage app if unused"
 * switched off ends the second. The alarms stay non-waking, so neither costs battery.
 */
final class Background {

    private Background() {}

    static boolean standbyExempt(Context ctx) {
        PowerManager pm = ctx.getSystemService(PowerManager.class);
        return pm == null || pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
    }

    static boolean hibernationExempt(Context ctx) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R || ctx.getPackageManager().isAutoRevokeWhitelisted();
    }

    static Intent standbyRequest(Context ctx) {
        return new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri(ctx));
    }

    static Intent hibernationSettings(Context ctx) {
        return new Intent(Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                ? Settings.ACTION_APPLICATION_DETAILS_SETTINGS : Intent.ACTION_AUTO_REVOKE_PERMISSIONS, uri(ctx));
    }

    private static Uri uri(Context ctx) {
        return Uri.fromParts("package", ctx.getPackageName(), null);
    }

    /** Both exemptions as shell commands (root or adb shell). */
    static String[] commands(String pkg) {
        return new String[] {
                "dumpsys deviceidle whitelist +" + pkg,
                "cmd appops set " + pkg + " AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore"};
    }
}
