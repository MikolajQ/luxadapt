/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** A short on-device log (last 300 lines), shown in the app — no root needed to see what happened. */
final class DiagLog {

    private static final String TAG = "LuxAdapt";
    private static final String FILE = "log.txt";
    private static final int KEEP = 300;

    private DiagLog() {}

    static synchronized void write(Context ctx, String msg) {
        Log.i(TAG, msg);
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(new Date()) + " " + msg + "\n";
        File f = new File(ctx.getFilesDir(), FILE);
        try {
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
            if (f.length() > KEEP * 160L) {
                List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
                List<String> tail = new ArrayList<>(lines.subList(Math.max(0, lines.size() - KEEP / 2), lines.size()));
                Files.write(f.toPath(), tail, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            Log.w(TAG, "log write failed", e);
        }
    }

    static synchronized String tail(Context ctx, int lines) {
        File f = new File(ctx.getFilesDir(), FILE);
        if (!f.exists()) return "";
        try {
            List<String> all = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
        } catch (IOException e) {
            return e.toString();
        }
    }
}
