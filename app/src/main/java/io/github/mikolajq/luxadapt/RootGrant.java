/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.content.Context;
import android.os.Process;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Grants the two permissions and the {@link Background} exemptions on a rooted phone, without a
 * computer: one {@code su} call running the same commands as over USB. Root is used for nothing else and never asked for unless the
 * user taps the button. Whether the phone is rooted cannot be told beforehand — KernelSU and APatch
 * hide su from apps not enabled in their manager, and do not prompt.
 */
final class RootGrant {

    /** Long enough to answer a superuser prompt. */
    private static final long TIMEOUT_MS = 60_000L;

    private RootGrant() {}

    /** Blocks until su is done; true if the app holds both permissions afterwards. */
    static boolean run(Context ctx) {
        int user = Process.myUid() / 100_000; // UserHandle.PER_USER_RANGE
        String result = exec("su", script(ctx.getPackageName(), user), TIMEOUT_MS);
        boolean granted = SystemBrightness.hasPermissions(ctx);
        DiagLog.write(ctx, "root: " + (granted ? "permissions granted" : "not granted (" + result + ")"));
        return granted;
    }

    static String script(String pkg, int user) {
        String grant = "/system/bin/pm grant --user " + user + " " + pkg + " ";
        return grant + SystemBrightness.PERM_CONFIGURE + " && " + grant + SystemBrightness.PERM_EVENTS
                + " && { /system/bin/dumpsys deviceidle whitelist +" + pkg
                + "; /system/bin/cmd appops set --user " + user + " " + pkg
                + " AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore; }";
    }

    /** Runs {@code su -c script}; returns a one-line description of how it ended. */
    static String exec(String su, String script, long timeoutMs) {
        java.lang.Process p = null;
        try {
            p = new ProcessBuilder(su, "-c", script).redirectErrorStream(true).start();
            p.getOutputStream().close(); // a su that falls back to a shell must not wait for input
            // the output is a line or two, so it fits in the pipe while we wait
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) return "su: no answer";
            String out = firstLine(p.getInputStream());
            return "su: exit " + p.exitValue() + (out.isEmpty() ? "" : ", " + out);
        } catch (IOException e) {
            return "su not available";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static String firstLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (int c; buf.size() < 120 && (c = in.read()) >= 0 && c != '\n'; ) buf.write(c);
        return new String(buf.toByteArray(), StandardCharsets.UTF_8).trim();
    }
}
