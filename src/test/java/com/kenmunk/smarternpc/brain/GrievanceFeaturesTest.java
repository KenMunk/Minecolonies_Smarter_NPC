package com.kenmunk.smarternpc.brain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GrievanceFeaturesTest
{
    private static final Personality AVERAGE = new Personality(0.5, 0.5, 0.5, 0.5);

    private static GrievanceFeatures.Facts facts(final GrievanceFeatures.Option o, final int sessions, final double days, final int shared,
        final double goodwill, final boolean petitioned, final int broken)
    {
        return new GrievanceFeatures.Facts(o, AVERAGE, sessions, days, shared, shared / 10.0, true, goodwill, 0.5, petitioned, 0, broken, 0.5, true);
    }

    private static double h(final GrievanceFeatures.Option o, final int sessions, final double days, final int shared, final double goodwill,
        final boolean petitioned, final int broken)
    {
        return GrievanceFeatures.heuristic(facts(o, sessions, days, shared, goodwill, petitioned, broken));
    }

    @Test
    void encodingHasTheDeclaredSizeAndOneHotOption()
    {
        final double[] x = GrievanceFeatures.encode(facts(GrievanceFeatures.Option.PETITION, 1, 2, 3, 0.2, false, 0));
        assertEquals(GrievanceFeatures.SIZE, x.length);
        assertEquals(1.0, x[GrievanceFeatures.Option.PETITION.ordinal()]);
        assertEquals(0.0, x[GrievanceFeatures.Option.STAY.ordinal()]);
        for (final double v : x)
        {
            assertTrue(v >= 0 && v <= 1);
        }
    }

    @Test
    void aFreshNeedIsWaitedOut()
    {
        assertTrue(h(GrievanceFeatures.Option.STAY, 0, 0.3, 2, 0, false, 0) > h(GrievanceFeatures.Option.PETITION, 0, 0.3, 2, 0, false, 0));
        assertTrue(h(GrievanceFeatures.Option.STAY, 0, 0.3, 2, 0, false, 0) > h(GrievanceFeatures.Option.PROTEST, 0, 0.3, 2, 0, false, 0));
    }

    @Test
    void aLongSharedUnmetNeedEscalatesAfterAPetition()
    {
        final double protest = h(GrievanceFeatures.Option.PROTEST, 3, 6, 8, 0, true, 1);
        assertTrue(protest > h(GrievanceFeatures.Option.STAY, 3, 6, 8, 0, true, 1), "an old, widely shared need should beat waiting");
        assertTrue(h(GrievanceFeatures.Option.PROTEST, 3, 6, 8, 0, false, 1) < protest, "no petition yet makes protest much less likely");
    }

    @Test
    void goodwillCalmsThings()
    {
        assertTrue(h(GrievanceFeatures.Option.PROTEST, 3, 6, 8, 0.9, true, 0) < h(GrievanceFeatures.Option.PROTEST, 3, 6, 8, 0.0, true, 0));
        assertTrue(GrievanceFeatures.pressure(facts(GrievanceFeatures.Option.STAY, 3, 6, 8, 0.9, true, 0))
            < GrievanceFeatures.pressure(facts(GrievanceFeatures.Option.STAY, 3, 6, 8, 0.0, true, 0)));
    }

    @Test
    void brokenPromisesRaisePressure()
    {
        assertTrue(GrievanceFeatures.pressure(facts(GrievanceFeatures.Option.STAY, 1, 2, 3, 0, true, 2))
            > GrievanceFeatures.pressure(facts(GrievanceFeatures.Option.STAY, 1, 2, 3, 0, true, 0)));
    }

    @Test
    void theTwoBrainsSaveSeparately()
    {
        final Brain grievance = Brain.fresh(Brain.GRIEVANCE);
        final Brain loaded = Brain.fromBytes(grievance.toBytes(), Brain.GRIEVANCE);
        assertEquals(Brain.GRIEVANCE, loaded.spec());
        // a craft brain's blob is not mistaken for a grievance brain (different feature version/shape): fresh instead
        final Brain craft = Brain.fresh();
        final Brain wrong = Brain.fromBytes(craft.toBytes(), Brain.GRIEVANCE);
        assertEquals(Brain.GRIEVANCE, wrong.spec());
        assertNotSame(craft, wrong);
        assertEquals(Brain.CRAFT, Brain.fromBytes(craft.toBytes()).spec());
    }
}
