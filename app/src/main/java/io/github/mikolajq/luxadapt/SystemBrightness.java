/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Android's brightness-configuration API (BrightnessConfiguration, BrightnessChangeEvent). It is a
 * system API: not in the public SDK, guarded by two permissions that are signature|privileged|
 * development. A privileged system app gets them from privapp-permissions; any other install gets
 * them once with {@code adb shell pm grant}, or {@link RootGrant}. Called by reflection, so the same source builds with
 * Gradle (public SDK) and in a ROM tree.
 */
final class SystemBrightness {

    static final String PERM_CONFIGURE = "android.permission.CONFIGURE_DISPLAY_BRIGHTNESS";
    static final String PERM_EVENTS = "android.permission.BRIGHTNESS_SLIDER_USAGE";

    /** A user correction as recorded by Android's BrightnessTracker. */
    static final class Event {
        final long timeMs;
        final float lux;
        final float nits;
        final float previousNits;

        Event(long timeMs, float lux, float nits, float previousNits) {
            this.timeMs = timeMs;
            this.lux = lux;
            this.nits = nits;
            this.previousNits = previousNits;
        }
    }

    private SystemBrightness() {}

    static boolean hasPermissions(Context ctx) {
        return ctx.checkSelfPermission(PERM_CONFIGURE) == PackageManager.PERMISSION_GRANTED
                && ctx.checkSelfPermission(PERM_EVENTS) == PackageManager.PERMISSION_GRANTED;
    }

    private static DisplayManager dm(Context ctx) {
        return ctx.getSystemService(DisplayManager.class);
    }

    /** The device's factory curve (from the display configuration), or null. */
    static Learner.Curve factoryCurve(Context ctx) throws ReflectiveOperationException {
        Object cfg = DisplayManager.class.getMethod("getDefaultBrightnessConfiguration").invoke(dm(ctx));
        return curveOf(cfg);
    }

    /** The configuration currently set for this user (by anyone), or null for the factory one. */
    static Learner.Curve currentCurve(Context ctx) throws ReflectiveOperationException {
        Object cfg = DisplayManager.class.getMethod("getBrightnessConfiguration").invoke(dm(ctx));
        return curveOf(cfg);
    }

    private static Learner.Curve curveOf(Object cfg) throws ReflectiveOperationException {
        if (cfg == null) return null;
        Object pair = cfg.getClass().getMethod("getCurve").invoke(cfg);
        float[] lux = (float[]) pair.getClass().getField("first").get(pair);
        float[] nits = (float[]) pair.getClass().getField("second").get(pair);
        return new Learner.Curve(lux, nits);
    }

    /** Sets the curve for the current user; Android keeps it across reboots. */
    static void apply(Context ctx, Learner.Curve curve, String description) throws ReflectiveOperationException {
        Class<?> builderClass = Class.forName("android.hardware.display.BrightnessConfiguration$Builder");
        Constructor<?> ctor = builderClass.getConstructor(float[].class, float[].class);
        Object builder = ctor.newInstance(curve.lux, curve.nits);
        try {
            builderClass.getMethod("setDescription", String.class).invoke(builder, description);
        } catch (ReflectiveOperationException ignored) {
            // only shown in dumpsys; not worth failing for
        }
        Object cfg = builderClass.getMethod("build").invoke(builder);
        Class<?> cfgClass = Class.forName("android.hardware.display.BrightnessConfiguration");
        DisplayManager.class.getMethod("setBrightnessConfiguration", cfgClass).invoke(dm(ctx), cfg);
    }

    /** Back to the factory curve. */
    static void reset(Context ctx) throws ReflectiveOperationException {
        Class<?> cfgClass = Class.forName("android.hardware.display.BrightnessConfiguration");
        DisplayManager.class.getMethod("setBrightnessConfiguration", cfgClass).invoke(dm(ctx), (Object) null);
    }

    /**
     * Manual slider corrections Android remembers (BrightnessTracker keeps at most 100, up to 30
     * days, so the app keeps its own history). Automatic changes are skipped.
     */
    static List<Event> corrections(Context ctx) throws ReflectiveOperationException {
        Object list = DisplayManager.class.getMethod("getBrightnessEvents").invoke(dm(ctx));
        List<Event> out = new ArrayList<>();
        if (!(list instanceof List)) return out;
        for (Object e : (List<?>) list) {
            Class<?> c = e.getClass();
            if (!c.getField("isUserSetBrightness").getBoolean(e)) continue;
            long time = c.getField("timeStamp").getLong(e);
            float nits = c.getField("brightness").getFloat(e);
            float previous = floatOr(c, e, "lastBrightness", Float.NaN);
            float[] lux = (float[]) c.getField("luxValues").get(e);
            long[] luxTime = (long[]) c.getField("luxTimestamps").get(e);
            float ambient = ambientLux(lux, luxTime);
            if (Float.isNaN(ambient) || !(nits > 0)) continue;
            out.add(new Event(time, ambient, nits, previous));
        }
        return out;
    }

    private static float floatOr(Class<?> c, Object o, String name, float fallback) {
        try {
            Field f = c.getField(name);
            return f.getFloat(o);
        } catch (ReflectiveOperationException ex) {
            return fallback;
        }
    }

    /** Mean of the light samples in the last 3 s before the correction. */
    static float ambientLux(float[] lux, long[] time) {
        if (lux == null || lux.length == 0) return Float.NaN;
        int n = lux.length;
        long last = (time != null && time.length == n) ? time[n - 1] : 0;
        double sum = 0;
        int count = 0;
        for (int i = n - 1; i >= 0; i--) {
            if (time != null && time.length == n && last - time[i] > 3000) break;
            sum += lux[i];
            count++;
        }
        return (float) (sum / count);
    }

    /** Whether the reflective API exists on this Android build at all. */
    static boolean apiPresent() {
        try {
            Class.forName("android.hardware.display.BrightnessConfiguration$Builder");
            Method m = DisplayManager.class.getMethod("getBrightnessEvents");
            return m != null;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }
}
