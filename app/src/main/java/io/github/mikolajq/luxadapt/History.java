/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/** The app's own record of corrections (Android forgets them after 30 days / 100 events). */
final class History {

    static final long KEEP_MS = 180L * 86_400_000L;
    private static final String FILE = "corrections.csv";

    private History() {}

    /** Merges new events into the stored history; returns the number of new ones. */
    static synchronized int merge(Context ctx, List<SystemBrightness.Event> events, long nowMs) throws IOException {
        TreeMap<Long, SystemBrightness.Event> all = load(ctx);
        int added = 0;
        for (SystemBrightness.Event e : events) {
            if (!all.containsKey(e.timeMs)) {
                all.put(e.timeMs, e);
                added++;
            }
        }
        boolean pruned = all.headMap(nowMs - KEEP_MS).size() > 0;
        all.headMap(nowMs - KEEP_MS).clear();
        if (added > 0 || pruned) save(ctx, all);
        return added;
    }

    static synchronized List<SystemBrightness.Event> all(Context ctx) throws IOException {
        return new ArrayList<>(load(ctx).values());
    }

    static synchronized void clear(Context ctx) {
        //noinspection ResultOfMethodCallIgnored
        new File(ctx.getFilesDir(), FILE).delete();
    }

    private static TreeMap<Long, SystemBrightness.Event> load(Context ctx) throws IOException {
        TreeMap<Long, SystemBrightness.Event> out = new TreeMap<>();
        File f = new File(ctx.getFilesDir(), FILE);
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                if (p.length < 3 || p[0].startsWith("#")) continue;
                try {
                    long t = Long.parseLong(p[0]);
                    float prev = p.length > 3 ? Float.parseFloat(p[3]) : Float.NaN;
                    out.put(t, new SystemBrightness.Event(t, Float.parseFloat(p[1]), Float.parseFloat(p[2]), prev));
                } catch (NumberFormatException ignored) {
                    // a damaged line costs one correction, not the history
                }
            }
        }
        return out;
    }

    private static void save(Context ctx, TreeMap<Long, SystemBrightness.Event> all) throws IOException {
        File f = new File(ctx.getFilesDir(), FILE);
        File tmp = new File(ctx.getFilesDir(), FILE + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write("# time_ms,lux,nits,previous_nits\n");
            for (SystemBrightness.Event e : all.values()) {
                w.write(String.format(Locale.ROOT, "%d,%.3f,%.4f,%.4f%n", e.timeMs, e.lux, e.nits, e.previousNits));
            }
        }
        if (!tmp.renameTo(f)) throw new IOException("cannot replace " + f);
    }
}
