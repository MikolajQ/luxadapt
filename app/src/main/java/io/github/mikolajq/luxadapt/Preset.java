/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

/**
 * A dimmer starting point than the factory curve, for the time before there are corrections and for
 * light levels nobody corrects. Pure Java, like {@link Learner}.
 *
 * <p>Defined in nits, not relative to the factory curve, so a preset looks alike on every phone.
 * VERY_DARK is what the author's corrections on two phones settled at; at 50 lx each following one
 * is twice as bright, up to about half of a typical factory curve. Towards daylight all of them run
 * into the factory curve (between {@link Learner#INDOOR_LUX} and {@link Learner#OUTDOOR_LUX}).
 */
enum Preset {
    VERY_DARK("very_dark", 60, 1.5, 2.2, 4, 4.3, 5, 6, 9, 25, 60),
    DARK("dark", 90, 1.8, 3, 6.5, 8, 10, 12, 18, 45, 90),
    MEDIUM("medium", 130, 2, 4, 11, 15, 20, 25, 38, 75, 130),
    SLIGHTLY_DIMMED("slightly_dimmed", 0, 2, 4.8, 17, 25, 40, 52, 75, 120, 175);

    /** Light levels of the values in the constructors; the last one is INDOOR_LUX. */
    private static final double[] LUX = {0, 1, 5, 10, 50, 100, 200, 500, Learner.INDOOR_LUX};

    /** Name in the preferences. */
    final String id;
    /** Indoor limit that comes with the preset, nits; 0 = none. The user can change it. */
    final int limitNits;
    private final double[] nits;

    Preset(String id, int limitNits, double... nits) {
        this.id = id;
        this.limitNits = limitNits;
        this.nits = nits;
    }

    /** Null for "no preset" and for names this version does not know. */
    static Preset byId(String id) {
        for (Preset p : values()) if (p.id.equals(id)) return p;
        return null;
    }

    /** The preset on the light levels of the factory curve; nowhere brighter than that. */
    Learner.Curve curve(Learner.Curve factory) {
        double[] u = new double[LUX.length], ln = new double[LUX.length];
        for (int i = 0; i < LUX.length; i++) {
            u[i] = Learner.u(LUX[i]);
            ln[i] = Math.log(nits[i]);
        }
        double indoor = Learner.u(Learner.INDOOR_LUX), outdoor = Learner.u(Learner.OUTDOOR_LUX);
        float[] out = factory.nits.clone();
        for (int k = 0; k < out.length; k++) {
            if (factory.lux[k] >= Learner.OUTDOOR_LUX) break;
            double x = Learner.u(factory.lux[k]);
            double t = Math.max(0, (x - indoor) / (outdoor - indoor));
            double v = (1 - t) * Learner.interpolate(u, ln, x) + t * Math.log(Math.max(out[k], 1e-3));
            out[k] = (float) Math.min(out[k], Math.exp(v));
            if (k > 0) out[k] = Math.max(out[k], out[k - 1]); // float rounding
        }
        return new Learner.Curve(factory.lux.clone(), out);
    }
}
