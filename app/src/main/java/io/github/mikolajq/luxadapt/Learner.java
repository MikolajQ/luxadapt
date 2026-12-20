/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java model (no Android dependencies, unit-tested on the JVM).
 *
 * <p>Each manual correction says "at this ambient light, at this time of day, I want this many
 * nits". The model works in log space relative to the factory curve:
 *
 * <pre>  ln(wanted / factory(lux)) = a(lux) + b(hour)</pre>
 *
 * a(lux) is a smooth function of log10(lux + 1), b(hour) a smooth periodic function of the time of
 * day. Both are kernel-weighted averages fitted by backfitting, shrunk towards 0 (the factory curve)
 * where there is little data: light levels the user never corrected keep the factory brightness (or
 * that of the {@link Preset} the user starts from, which then takes the factory curve's place).
 * Recent corrections count more (half-life), outliers (a slip of the slider) are dropped by a
 * Tukey biweight. The result is made monotonic (pool adjacent violators) as Android requires.
 */
public final class Learner {

    /** One manual correction of the brightness slider. */
    public static final class Correction {
        public final long timeMs;
        public final int minuteOfDay;   // local time, 0..1439
        public final float lux;
        public final float nits;

        public Correction(long timeMs, int minuteOfDay, float lux, float nits) {
            this.timeMs = timeMs;
            this.minuteOfDay = minuteOfDay;
            this.lux = lux;
            this.nits = nits;
        }
    }

    /** A brightness curve: strictly increasing lux starting at 0, non-decreasing nits. */
    public static final class Curve {
        public final float[] lux;
        public final float[] nits;

        public Curve(float[] lux, float[] nits) {
            if (lux.length != nits.length || lux.length < 2) {
                throw new IllegalArgumentException("curve needs at least two points");
            }
            this.lux = lux;
            this.nits = nits;
        }

        /** Nits at the given lux: linear in lux between points, like Android's spline at the knots. */
        public double nitsAt(double l) {
            if (l <= lux[0]) return nits[0];
            int n = lux.length;
            if (l >= lux[n - 1]) return nits[n - 1];
            int i = Arrays.binarySearch(lux, (float) l);
            if (i >= 0) return nits[i];
            i = -i - 2;
            double t = (l - lux[i]) / (lux[i + 1] - lux[i]);
            return nits[i] + t * (nits[i + 1] - nits[i]);
        }
    }

    /** Tunables; defaults chosen on a month of real corrections (see LearnerTest). */
    public static final class Params {
        public double halfLifeDays = 30;
        public double maxAgeDays = 180;
        /** Width of the light kernel, in decades of (lux + 1). */
        public double sigmaDecades = 0.3;
        /** Prior weight pulling a(lux) towards the factory curve, in "fresh corrections". */
        public double priorLux = 0.3;
        /** Width of the time-of-day kernel, in hours. */
        public double sigmaHours = 1.5;
        /** Prior weight pulling b(hour) towards 0. */
        public double priorHour = 1;
        /** Tukey biweight cut-off in ln units (1.2 ≈ factor 3.3 from the fit). */
        public double tukeyC = 1.2;
        /** Slider drags produce several events in a row; only the last of a burst counts. */
        public long burstMs = 10_000;
        /** Never go below this (Android may clamp to the panel's minimum anyway). */
        public double minNits = 0.5;
    }

    /** The fitted model. */
    public static final class Model {
        /** What the offsets are relative to: the factory curve, or a {@link Preset}. */
        public final Curve start;
        /** a(lux) at the starting curve's lux points, ln units. */
        public final double[] lightOffset;
        /** b(hour) for hours 0..23 (evaluated at h:30), ln units. */
        public final double[] hourOffset;
        /**
         * How much data backs each lux point, 0..1. The time-of-day offset is scaled by it, so an
         * evening learned indoors does not dim the screen in sunlight nobody has corrected yet.
         */
        public final double[] support;
        /** Corrections that went into the fit (after burst removal and age limit). */
        public final List<Correction> used;
        /** Final weight of each used correction (recency × robustness); 0 = outlier. */
        public final double[] weight;
        final Params params;
        private final double[] grid;

        Model(Curve start, double[] lightOffset, double[] hourOffset, double[] support,
                List<Correction> used, double[] weight, Params params) {
            this.start = start;
            this.lightOffset = lightOffset;
            this.hourOffset = hourOffset;
            this.support = support;
            this.used = used;
            this.weight = weight;
            this.params = params;
            this.grid = gridU(start);
        }

        public int outliers() {
            int n = 0;
            for (double w : weight) if (w == 0) n++;
            return n;
        }

        /** The curve to use during the given hour (0..23). */
        public Curve curveForHour(int hour) {
            int n = start.lux.length;
            double[] ln = new double[n];
            double max = Math.log(start.nits[n - 1]);
            for (int k = 0; k < n; k++) {
                double v = Math.log(Math.max(start.nits[k], 1e-3)) + lightOffset[k] + hourOffset[hour] * support[k];
                ln[k] = Math.min(Math.max(v, Math.log(params.minNits)), max);
            }
            poolAdjacentViolators(ln);
            float[] nits = new float[n];
            for (int k = 0; k < n; k++) nits[k] = (float) Math.exp(ln[k]);
            for (int k = 1; k < n; k++) if (nits[k] < nits[k - 1]) nits[k] = nits[k - 1]; // float rounding
            return new Curve(start.lux.clone(), nits);
        }

        /** Model prediction in nits (before monotonic smoothing), for diagnostics. */
        public double predict(double lux, int minuteOfDay) {
            double u = u(lux);
            return start.nitsAt(lux) * Math.exp(lightAt(u) + hourAt(minuteOfDay) * interpolate(grid, support, u));
        }

        double lightAt(double u) {
            return interpolate(grid, lightOffset, u);
        }

        double hourAt(int minuteOfDay) {
            // linear between hour centres (h:30), periodic
            double h = minuteOfDay / 60.0 - 0.5;
            int h0 = (int) Math.floor(h);
            double t = h - h0;
            return hourOffset[Math.floorMod(h0, 24)] * (1 - t) + hourOffset[Math.floorMod(h0 + 1, 24)] * t;
        }
    }

    private Learner() {}

    static double u(double lux) {
        return Math.log10(Math.max(lux, 0) + 1);
    }

    static double[] gridU(Curve c) {
        double[] g = new double[c.lux.length];
        for (int k = 0; k < g.length; k++) g[k] = u(c.lux[k]);
        return g;
    }

    /** Drops all but the last correction of each slider drag, and corrections older than maxAgeDays. */
    public static List<Correction> clean(List<Correction> in, long nowMs, Params p) {
        List<Correction> sorted = new ArrayList<>(in);
        Collections.sort(sorted, (x, y) -> Long.compare(x.timeMs, y.timeMs));
        List<Correction> out = new ArrayList<>();
        long oldest = nowMs - (long) (p.maxAgeDays * 86_400_000L);
        for (int i = 0; i < sorted.size(); i++) {
            Correction c = sorted.get(i);
            if (c.timeMs < oldest || c.timeMs > nowMs + 3_600_000L) continue;
            if (!(c.nits > 0) || !(c.lux >= 0)) continue;
            if (i + 1 < sorted.size() && sorted.get(i + 1).timeMs - c.timeMs < p.burstMs) continue;
            out.add(c);
        }
        return out;
    }

    public static Model fit(Curve start, List<Correction> corrections, long nowMs, Params p) {
        List<Correction> used = clean(corrections, nowMs, p);
        int n = used.size();
        double[] grid = gridU(start);
        double[] a = new double[grid.length];
        double[] b = new double[24];
        double[] support = new double[grid.length];
        double[] r = new double[n];
        double[] ui = new double[n];
        double[] recency = new double[n];
        double[] w = new double[n];
        for (int i = 0; i < n; i++) {
            Correction c = used.get(i);
            ui[i] = u(c.lux);
            r[i] = Math.log(c.nits) - Math.log(Math.max(start.nitsAt(c.lux), 1e-3));
            double ageDays = Math.max(0, (nowMs - c.timeMs) / 86_400_000.0);
            recency[i] = Math.pow(0.5, ageDays / p.halfLifeDays);
            w[i] = recency[i];
        }
        // precomputed kernels
        double[][] kl = new double[grid.length][n];
        for (int k = 0; k < grid.length; k++) {
            for (int i = 0; i < n; i++) {
                double d = (grid[k] - ui[i]) / p.sigmaDecades;
                kl[k][i] = Math.exp(-0.5 * d * d);
            }
        }
        double[][] kh = new double[24][n];
        for (int h = 0; h < 24; h++) {
            for (int i = 0; i < n; i++) {
                double d = Math.abs((h + 0.5) - used.get(i).minuteOfDay / 60.0);
                d = Math.min(d, 24 - d) / p.sigmaHours;
                kh[h][i] = Math.exp(-0.5 * d * d);
            }
        }
        Model m = new Model(start, a, b, support, used, w, p);
        for (int round = 0; round < 4; round++) {
            for (int iter = 0; iter < 10; iter++) {
                for (int k = 0; k < grid.length; k++) {
                    double s = 0, sw = 0;
                    for (int i = 0; i < n; i++) {
                        double wk = w[i] * kl[k][i];
                        s += wk * (r[i] - m.hourAt(used.get(i).minuteOfDay));
                        sw += wk;
                    }
                    a[k] = s / (sw + p.priorLux);
                    support[k] = sw / (sw + p.priorLux);
                }
                for (int h = 0; h < 24; h++) {
                    double s = 0, sw = 0;
                    for (int i = 0; i < n; i++) {
                        double wk = w[i] * kh[h][i];
                        s += wk * (r[i] - m.lightAt(ui[i]));
                        sw += wk;
                    }
                    b[h] = s / (sw + p.priorHour);
                }
            }
            if (round == 3) break;
            for (int i = 0; i < n; i++) {
                double e = (r[i] - m.lightAt(ui[i]) - m.hourAt(used.get(i).minuteOfDay)) / p.tukeyC;
                double t = Math.abs(e) < 1 ? (1 - e * e) * (1 - e * e) : 0;
                w[i] = recency[i] * t;
            }
        }
        return m;
    }

    static double interpolate(double[] xs, double[] ys, double x) {
        int n = xs.length;
        if (x <= xs[0]) return ys[0];
        if (x >= xs[n - 1]) return ys[n - 1];
        int i = Arrays.binarySearch(xs, x);
        if (i >= 0) return ys[i];
        i = -i - 2;
        double t = (x - xs[i]) / (xs[i + 1] - xs[i]);
        return ys[i] + t * (ys[i + 1] - ys[i]);
    }

    /** In-place isotonic (non-decreasing) regression with equal weights. */
    static void poolAdjacentViolators(double[] y) {
        int n = y.length;
        double[] val = new double[n];
        int[] len = new int[n];
        int top = -1;
        for (int i = 0; i < n; i++) {
            top++;
            val[top] = y[i];
            len[top] = 1;
            while (top > 0 && val[top - 1] > val[top]) {
                int l = len[top - 1] + len[top];
                val[top - 1] = (val[top - 1] * len[top - 1] + val[top] * len[top]) / l;
                len[top - 1] = l;
                top--;
            }
        }
        int i = 0;
        for (int s = 0; s <= top; s++) {
            for (int j = 0; j < len[s]; j++) y[i++] = val[s];
        }
    }

    /** Up to this much light the indoor limit applies in full … */
    static final double INDOOR_LUX = 1000;
    /** … and from here on (daylight) not at all; in between it rises smoothly. */
    static final double OUTDOOR_LUX = 5000;

    /** The curve kept at or below {@code limitNits} indoors; sunlight is not limited. 0 = no limit. */
    public static Curve limitIndoors(Curve c, double limitNits) {
        int n = c.lux.length;
        double max = c.nits[n - 1];
        if (!(limitNits > 0) || limitNits >= max) return c;
        float[] nits = c.nits.clone();
        for (int k = 0; k < n; k++) {
            if (c.lux[k] >= OUTDOOR_LUX) break;
            double t = Math.max(0, (u(c.lux[k]) - u(INDOOR_LUX)) / (u(OUTDOOR_LUX) - u(INDOOR_LUX)));
            nits[k] = (float) Math.min(nits[k], limitNits * Math.pow(max / limitNits, t));
        }
        return new Curve(c.lux.clone(), nits);
    }

    /** Largest |ln| difference between two curves on the same lux points. */
    public static double distance(Curve x, Curve y) {
        if (x == null || y == null || !Arrays.equals(x.lux, y.lux)) return Double.POSITIVE_INFINITY;
        double d = 0;
        for (int k = 0; k < x.lux.length; k++) {
            d = Math.max(d, Math.abs(Math.log(Math.max(x.nits[k], 1e-3)) - Math.log(Math.max(y.nits[k], 1e-3))));
        }
        return d;
    }
}
