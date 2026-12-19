/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.Test;

public class LearnerTest {

    private static final long DAY = 86_400_000L;
    private static final long NOW = 1_800_000_000_000L;

    /** The factory curve of a OnePlus 9 Pro (46 points, 0 … 255 108 lx). */
    private static Learner.Curve factory() throws Exception {
        List<float[]> rows = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                LearnerTest.class.getResourceAsStream("/op9pro-default-curve.csv"), StandardCharsets.UTF_8))) {
            r.readLine();
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                rows.add(new float[] {Float.parseFloat(p[0]), Float.parseFloat(p[1])});
            }
        }
        float[] lux = new float[rows.size()], nits = new float[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            lux[i] = rows.get(i)[0];
            nits[i] = rows.get(i)[1];
        }
        return new Learner.Curve(lux, nits);
    }

    /** n corrections a day apart at random indoor light, wanting factor × factory (± noise). */
    private static List<Learner.Correction> indoor(Learner.Curve f, int n, double factor, int minute, long seed) {
        Random rnd = new Random(seed);
        List<Learner.Correction> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            float lux = (float) Math.pow(10, 0.5 + 1.5 * rnd.nextDouble()); // 3 … 100 lx
            double noise = Math.exp(0.15 * rnd.nextGaussian());
            out.add(new Learner.Correction(NOW - (i + 1) * DAY + minute * 60_000L, minute, lux,
                    (float) (f.nitsAt(lux) * factor * noise)));
        }
        return out;
    }

    private static void assertMonotonic(Learner.Curve c) {
        assertEquals(0f, c.lux[0], 0f);
        for (int k = 1; k < c.lux.length; k++) {
            assertTrue("lux strictly increasing", c.lux[k] > c.lux[k - 1]);
            assertTrue("nits non-decreasing", c.nits[k] >= c.nits[k - 1]);
        }
    }

    @Test
    public void noCorrectionsKeepsTheFactoryCurve() throws Exception {
        Learner.Curve f = factory();
        Learner.Model m = Learner.fit(f, new ArrayList<>(), NOW, new Learner.Params());
        for (int h = 0; h < 24; h++) {
            assertTrue(Learner.distance(f, m.curveForHour(h)) < 1e-4);
        }
    }

    @Test
    public void learnsADimmerIndoorCurveAndKeepsSunlight() throws Exception {
        Learner.Curve f = factory();
        Learner.Model m = Learner.fit(f, indoor(f, 40, 0.1, 12 * 60, 1), NOW, new Learner.Params());
        Learner.Curve c = m.curveForHour(12);
        assertMonotonic(c);
        double ratio = c.nitsAt(30) / f.nitsAt(30);
        assertTrue("indoor ≈ 10 % of factory, got " + ratio, ratio > 0.07 && ratio < 0.14);
        double sun = c.nitsAt(20_000) / f.nitsAt(20_000);
        assertTrue("sunlight stays near factory, got " + sun, sun > 0.9);
    }

    @Test
    public void ignoresASlipOfTheSlider() throws Exception {
        Learner.Curve f = factory();
        List<Learner.Correction> cs = indoor(f, 30, 0.1, 20 * 60, 2);
        cs.add(new Learner.Correction(NOW - DAY / 2, 20 * 60, 10f, 500f)); // slid all the way up
        Learner.Model m = Learner.fit(f, cs, NOW, new Learner.Params());
        assertEquals(1, m.outliers());
        double ratio = m.curveForHour(20).nitsAt(10) / f.nitsAt(10);
        assertTrue("slip ignored, got " + ratio, ratio < 0.14);
    }

    @Test
    public void learnsDimmerEvenings() throws Exception {
        Learner.Curve f = factory();
        List<Learner.Correction> cs = indoor(f, 30, 0.2, 10 * 60, 3);
        cs.addAll(indoor(f, 30, 0.1, 21 * 60, 4));
        Learner.Model m = Learner.fit(f, cs, NOW, new Learner.Params());
        double morning = m.curveForHour(10).nitsAt(30), evening = m.curveForHour(21).nitsAt(30);
        assertTrue("evening ≈ half of morning, got " + evening / morning,
                evening / morning > 0.4 && evening / morning < 0.65);
    }

    @Test
    public void onlyTheLastEventOfADragCounts() {
        Learner.Params p = new Learner.Params();
        List<Learner.Correction> cs = new ArrayList<>();
        cs.add(new Learner.Correction(NOW - 60_000, 0, 10, 40));
        cs.add(new Learner.Correction(NOW - 58_000, 0, 10, 8));
        cs.add(new Learner.Correction(NOW - 57_000, 0, 10, 5));
        cs.add(new Learner.Correction(NOW - 1_000, 0, 10, 6));
        List<Learner.Correction> out = Learner.clean(cs, NOW, p);
        assertEquals(2, out.size());
        assertEquals(5f, out.get(0).nits, 0f);
    }

    @Test
    public void indoorLimitCapsIndoorsAndLeavesSunlight() throws Exception {
        Learner.Curve f = factory();
        Learner.Curve c = Learner.fit(f, indoor(f, 40, 5, 12 * 60, 5), NOW, new Learner.Params()).curveForHour(12);
        Learner.Curve l = Learner.limitIndoors(c, 60);
        assertMonotonic(l);
        assertTrue("limit matters in this test", c.nitsAt(100) > 100);
        for (int k = 0; k < l.lux.length; k++) {
            assertTrue(l.nits[k] <= c.nits[k]);
            if (l.lux[k] <= 1000) assertTrue(l.nits[k] <= 60.01);
            if (l.lux[k] >= 5000) assertEquals(c.nits[k], l.nits[k], 0f);
        }
        assertTrue("no limit = same curve", Learner.limitIndoors(c, 0) == c);
        assertTrue("limit above the panel = same curve", Learner.limitIndoors(c, 1e5) == c);
    }

    @Test
    public void oldCorrectionsAreDropped() {
        Learner.Params p = new Learner.Params();
        List<Learner.Correction> cs = new ArrayList<>();
        cs.add(new Learner.Correction(NOW - 200 * DAY, 0, 10, 5));
        cs.add(new Learner.Correction(NOW - 2 * DAY, 0, 10, 5));
        assertEquals(1, Learner.clean(cs, NOW, p).size());
    }

    @Test
    public void poolAdjacentViolators() {
        double[] y = {1, 3, 2, 2, 5, 4};
        Learner.poolAdjacentViolators(y);
        assertEquals(1, y[0], 1e-9);
        assertEquals(7.0 / 3, y[1], 1e-9);
        assertEquals(7.0 / 3, y[3], 1e-9);
        assertEquals(4.5, y[4], 1e-9);
        assertEquals(4.5, y[5], 1e-9);
    }
}
