/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class PresetTest {

    private static final long NOW = 1_800_000_000_000L;
    /** A phone with few points in its curve, and one whose factory curve is already dim. */
    private static final Learner.Curve SPARSE = new Learner.Curve(
            new float[] {0, 8, 25, 100, 500, 1500, 5000, 20000}, new float[] {2, 21, 60, 120, 190, 270, 420, 420});
    private static final Learner.Curve DIM = new Learner.Curve(
            new float[] {0, 10, 50, 1000, 10000}, new float[] {1, 5, 15, 200, 500});

    private static Learner.Curve[] factories() throws Exception {
        return new Learner.Curve[] {LearnerTest.factory(), SPARSE, DIM};
    }

    @Test
    public void everyCurveIsValidAndNowhereBrighterThanFactory() throws Exception {
        for (Learner.Curve f : factories()) {
            for (Preset p : Preset.values()) {
                Learner.Curve c = p.curve(f);
                LearnerTest.assertMonotonic(c);
                for (int k = 0; k < c.lux.length; k++) {
                    assertTrue(c.nits[k] <= f.nits[k]);
                    if (c.lux[k] >= Learner.OUTDOOR_LUX) assertEquals("sunlight", f.nits[k], c.nits[k], 0f);
                }
            }
        }
    }

    @Test
    public void eachPresetIsBrighterThanTheOneBefore() throws Exception {
        Learner.Curve f = LearnerTest.factory();
        double[] at50 = {5, 10, 20, 40};
        for (int i = 0; i < at50.length; i++) {
            Learner.Curve c = Preset.values()[i].curve(f);
            assertEquals(at50[i], c.nitsAt(50), 0.05 * at50[i]);
            if (i == 0) continue;
            Learner.Curve darker = Preset.values()[i - 1].curve(f);
            for (int k = 0; k < c.lux.length; k++) assertTrue(c.nits[k] >= darker.nits[k]);
        }
    }

    @Test
    public void thePresetsOwnLimitDoesNotCutIt() throws Exception {
        for (Learner.Curve f : factories()) {
            for (Preset p : Preset.values()) {
                Learner.Curve c = p.curve(f);
                assertTrue(Learner.distance(c, Learner.limitIndoors(c, p.limitNits)) < 1e-3);
            }
        }
    }

    @Test
    public void correctionsMoveThePresetWhereTheyAreMade() throws Exception {
        Learner.Curve start = Preset.VERY_DARK.curve(LearnerTest.factory());
        List<Learner.Correction> cs = new ArrayList<>();
        for (int i = 0; i < 10; i++) cs.add(new Learner.Correction(NOW - i * 3_600_000L, 720, 30, 12));
        Learner.Model m = Learner.fit(start, cs, NOW, new Learner.Params());
        assertEquals(12, m.curveForHour(12).nitsAt(30), 1.5);
        assertEquals(start.nitsAt(3000), m.curveForHour(12).nitsAt(3000), 0.05 * start.nitsAt(3000));
        Learner.Model none = Learner.fit(start, new ArrayList<>(), NOW, new Learner.Params());
        assertTrue("no corrections = the preset", Learner.distance(start, none.curveForHour(12)) < 1e-4);
    }

    @Test
    public void idsAreStable() {
        for (Preset p : Preset.values()) assertEquals(p, Preset.byId(p.id));
        assertNull(Preset.byId(null));
        assertNull(Preset.byId("from_a_newer_version"));
    }
}
