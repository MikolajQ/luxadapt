/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.PowerManager;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One pass: collect new corrections, refit, apply the curve for the current hour, schedule the
 * next pass. Runs from the app, from boot and from a non-waking alarm — at the next hour where
 * the curve changes, and at least every 6 hours (when the phone is awake anyway).
 */
final class Engine {

    static final String DESCRIPTION_PREFIX = "LuxAdapt";
    /** Below this many usable corrections the factory curve stays. */
    static final int MIN_CORRECTIONS = 3;
    /** Curves closer than this (ln units, ≈3 %) count as equal — no re-apply, no alarm. */
    static final double SAME = 0.03;
    /** Applying a curve drops the user's current slider tweak, so not right after one. */
    static final long HANDS_OFF_MS = 10 * 60_000L;
    static final long RETRY_MS = 15 * 60_000L;
    static final long MAX_INTERVAL_MS = 6 * 3_600_000L;

    enum Mode { NORMAL, FORCE, PREVIEW }

    static final class Status {
        boolean api;
        boolean permitted;
        /** Android knows no nits on this phone, so it takes no custom curve and records no corrections. */
        boolean noNits;
        boolean enabled;
        int limitNits;
        /** Null = learning starts from the factory curve. */
        Preset preset;
        long presetSinceMs;
        String error;
        Learner.Curve factory;
        Learner.Curve shown;
        Learner.Model model;
        int stored;
        int hour;
        boolean ours;
        long nextRunMs;
        double errorFactory = Double.NaN;
        double errorLearned = Double.NaN;
    }

    private Engine() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("state", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean("enabled", true);
    }

    /** Highest brightness indoors, nits; 0 = no limit. */
    static int limitNits(Context ctx) {
        return prefs(ctx).getInt("limit_nits", 0);
    }

    /** The preset chosen as the starting point, or null. */
    static Preset preset(Context ctx) {
        return Preset.byId(prefs(ctx).getString("preset", null));
    }

    /**
     * Starts over from a preset: only corrections made from now on shape its curve. Null goes back to
     * the factory curve and all corrections ever made. A preset brings its own indoor limit; the
     * user's limit from before comes back with null.
     */
    static void choosePreset(Context ctx, Preset preset) {
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor e = p.edit();
        boolean had = preset(ctx) != null;
        if (preset != null) {
            if (!had) e.putInt("limit_own", limitNits(ctx));
            e.putString("preset", preset.id);
            e.putLong("preset_since", System.currentTimeMillis());
            e.putInt("limit_nits", preset.limitNits);
        } else if (had) {
            e.remove("preset").remove("preset_since").remove("limit_own");
            e.putInt("limit_nits", p.getInt("limit_own", 0));
        }
        e.apply();
        DiagLog.write(ctx, "starting point: " + (preset != null ? preset.id : "factory curve"));
    }

    /** What to set for the hour: learned (or still starting) curve within the limit; null = factory as is. */
    private static Learner.Curve target(Learner.Model m, Learner.Curve factory, boolean learned, int hour,
            int limitNits) {
        Learner.Curve base = learned ? m.curveForHour(hour) : m.start;
        Learner.Curve limited = Learner.limitIndoors(base, limitNits);
        return limited == factory ? null : limited;
    }

    static synchronized Status run(Context ctx, String reason, Mode mode) {
        Status s = new Status();
        long now = System.currentTimeMillis();
        s.api = SystemBrightness.apiPresent();
        s.permitted = SystemBrightness.hasPermissions(ctx);
        s.enabled = enabled(ctx);
        s.limitNits = limitNits(ctx);
        s.preset = preset(ctx);
        s.presetSinceMs = s.preset != null ? prefs(ctx).getLong("preset_since", 0) : 0;
        ZonedDateTime local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault());
        s.hour = local.getHour();
        if (!s.api || !s.permitted) {
            if (mode != Mode.PREVIEW) DiagLog.write(ctx, reason + ": " + (s.api ? "no permission" : "API missing"));
            return s;
        }
        try {
            s.factory = factory(ctx);
            if (s.factory == null) {
                s.noNits = true;
                if (mode != Mode.PREVIEW) {
                    DiagLog.write(ctx, reason + ": no factory brightness curve in nits on this phone");
                    cancel(ctx); // only a system update can change it, and the boot after it runs us again
                }
                return s;
            }
            List<SystemBrightness.Event> fresh = SystemBrightness.corrections(ctx);
            int added = History.merge(ctx, fresh, now);
            List<SystemBrightness.Event> history = History.all(ctx);
            s.stored = history.size();
            long lastCorrection = 0;
            List<Learner.Correction> corrections = new ArrayList<>();
            for (SystemBrightness.Event e : history) {
                lastCorrection = Math.max(lastCorrection, e.timeMs);
                if (e.timeMs < s.presetSinceMs) continue;
                ZonedDateTime t = Instant.ofEpochMilli(e.timeMs).atZone(ZoneId.systemDefault());
                corrections.add(new Learner.Correction(e.timeMs, t.getHour() * 60 + t.getMinute(), e.lux, e.nits));
            }
            Learner.Curve start = s.preset != null ? s.preset.curve(s.factory) : s.factory;
            Learner.Model m = Learner.fit(start, corrections, now, new Learner.Params());
            s.model = m;
            errors(s);
            // getDescription() is a hidden API, so "ours" = what is set equals what we set last
            Learner.Curve current = SystemBrightness.currentCurve(ctx);
            Learner.Curve lastApplied = decode(prefs(ctx).getString("applied", null));
            s.ours = current != null && Learner.distance(current, lastApplied) < 1e-3;
            boolean learned = m.used.size() >= MIN_CORRECTIONS;
            Learner.Curve target = target(m, s.factory, learned, s.hour, s.limitNits);
            s.shown = target != null ? target : s.factory;
            if (mode == Mode.PREVIEW) return s;

            if (!s.enabled) {
                if (s.ours) {
                    SystemBrightness.reset(ctx);
                    prefs(ctx).edit().remove("applied").apply();
                    s.ours = false;
                    DiagLog.write(ctx, reason + ": disabled, factory curve restored");
                }
                cancel(ctx);
                return s;
            }

            boolean change = target == null ? s.ours : Learner.distance(target, current) > SAME;
            if (change) {
                PowerManager pm = ctx.getSystemService(PowerManager.class);
                boolean handsOn = pm != null && pm.isInteractive() && now - lastCorrection < HANDS_OFF_MS;
                if (handsOn && mode != Mode.FORCE) {
                    s.nextRunMs = now + RETRY_MS;
                    schedule(ctx, s.nextRunMs);
                    DiagLog.write(ctx, reason + ": +" + added + " corrections; slider used "
                            + (now - lastCorrection) / 60_000 + " min ago, retry in 15 min");
                    return s;
                }
                if (target == null) {
                    SystemBrightness.reset(ctx);
                    prefs(ctx).edit().remove("applied").apply();
                    s.ours = false;
                } else {
                    SystemBrightness.apply(ctx, target, String.format(Locale.ROOT, "%s %02d:00 n=%d",
                            DESCRIPTION_PREFIX, s.hour, m.used.size()));
                    prefs(ctx).edit().putString("applied", encode(target)).apply();
                    s.ours = true;
                }
            }
            if (!change && target != null && !s.ours) {
                // already in place (e.g. reinstall): adopt it, so "off" can restore the factory curve
                prefs(ctx).edit().putString("applied", encode(current)).apply();
                s.ours = true;
            }
            s.nextRunMs = nextRun(m, s.factory, learned, s.limitNits, target, local, now);
            schedule(ctx, s.nextRunMs);
            DiagLog.write(ctx, String.format(Locale.ROOT, "%s: +%d corrections (%d used, %d outliers)%s%s; %s; next %tR",
                    reason, added, m.used.size(), m.outliers(),
                    s.preset != null ? "; preset " + s.preset.id : "",
                    s.limitNits > 0 ? "; indoor limit " + s.limitNits + " nits" : "",
                    change ? (target == null ? "factory curve" : "applied " + describe(target, s.factory))
                            : "unchanged", s.nextRunMs));
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            s.error = cause.getClass().getSimpleName() + ": " + cause.getMessage();
            DiagLog.write(ctx, reason + ": ERROR " + s.error);
            if (mode != Mode.PREVIEW && s.enabled) schedule(ctx, now + MAX_INTERVAL_MS);
        }
        return s;
    }

    private static long nextRun(Learner.Model m, Learner.Curve factory, boolean learned, int limitNits,
            Learner.Curve target, ZonedDateTime local, long now) {
        long next = now + MAX_INTERVAL_MS;
        if (!learned) return next;
        ZonedDateTime hourStart = local.withMinute(0).withSecond(0).withNano(0);
        for (int d = 1; d <= 24; d++) {
            ZonedDateTime t = hourStart.plusHours(d);
            if (Learner.distance(target(m, factory, true, t.getHour(), limitNits), target) > SAME) {
                return Math.min(next, t.toInstant().toEpochMilli() + 5_000);
            }
        }
        return next;
    }

    /** "50 lx: 76→6 nits" — the change at a typical indoor light level. */
    static String describe(Learner.Curve c, Learner.Curve factory) {
        return String.format(Locale.ROOT, "50 lx: %.0f→%.1f nits", factory.nitsAt(50), c.nitsAt(50));
    }

    /** Recency-weighted mean |ln error| of the factory curve and of the model on the corrections. */
    private static void errors(Status s) {
        Learner.Model m = s.model;
        double ef = 0, el = 0, w = 0;
        for (int i = 0; i < m.used.size(); i++) {
            if (m.weight[i] <= 0) continue;
            Learner.Correction c = m.used.get(i);
            double t = Math.log(c.nits);
            ef += m.weight[i] * Math.abs(t - Math.log(Math.max(s.factory.nitsAt(c.lux), 1e-3)));
            el += m.weight[i] * Math.abs(t - Math.log(Math.max(m.curveForHour(c.minuteOfDay / 60).nitsAt(c.lux), 1e-3)));
            w += m.weight[i];
        }
        if (w > 0 && m.used.size() >= MIN_CORRECTIONS) {
            s.errorFactory = Math.exp(ef / w);
            s.errorLearned = Math.exp(el / w);
        }
    }

    /** Null on phones whose display configuration has no brightness in nits. */
    private static Learner.Curve factory(Context ctx) throws ReflectiveOperationException {
        SharedPreferences p = prefs(ctx);
        Learner.Curve c = SystemBrightness.factoryCurve(ctx);
        if (c != null) {
            p.edit().putString("factory", encode(c)).apply();
            return c;
        }
        return decode(p.getString("factory", null));
    }

    static String encode(Learner.Curve c) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < c.lux.length; i++) {
            if (i > 0) b.append(';');
            b.append(c.lux[i]).append(':').append(c.nits[i]);
        }
        return b.toString();
    }

    static Learner.Curve decode(String s) {
        if (s == null || s.isEmpty()) return null;
        String[] parts = s.split(";");
        float[] lux = new float[parts.length], nits = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String[] p = parts[i].split(":");
            lux[i] = Float.parseFloat(p[0]);
            nits[i] = Float.parseFloat(p[1]);
        }
        return new Learner.Curve(lux, nits);
    }

    private static PendingIntent alarmIntent(Context ctx) {
        return PendingIntent.getBroadcast(ctx, 0, new Intent(ctx, AlarmReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Non-waking: if the phone sleeps through it, it fires when the screen comes on. */
    static void schedule(Context ctx, long atMs) {
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am != null) am.setWindow(AlarmManager.RTC, atMs, 5 * 60_000L, alarmIntent(ctx));
    }

    static void cancel(Context ctx) {
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am != null) am.cancel(alarmIntent(ctx));
    }
}
