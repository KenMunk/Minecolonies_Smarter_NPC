package com.kenmunk.smarternpc.brain;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreferenceNetTest
{
    private static final UUID ALICE = new UUID(0x1234_5678_9abcL, 0xfedc_ba98_7654L);

    private static double meanError(final PreferenceNet net, final Makeup truth, final Personality p, final long seed)
    {
        final SplittableRandom r = new SplittableRandom(seed);
        final Satisfaction.Coefficients k = Satisfaction.Coefficients.of(p);
        double err = 0;
        final int n = 400;
        for (int i = 0; i < n; i++)
        {
            final WorkDay d = PreferenceNet.randomDay(r);
            err += Math.abs(net.predict(d) - Satisfaction.expected(truth, k, d));
        }
        return err / n;
    }

    @Test
    void startingWeightsAreDeterministicPerCitizen()
    {
        final Makeup m = Makeup.founder(ALICE);
        final Personality p = Personality.of(ALICE);
        final PreferenceNet a = PreferenceNet.create(ALICE, m, p);
        final PreferenceNet b = PreferenceNet.create(ALICE, m, p);
        final SplittableRandom r = new SplittableRandom(1);
        for (int i = 0; i < 20; i++)
        {
            final WorkDay d = PreferenceNet.randomDay(r);
            assertEquals(a.predict(d), b.predict(d), 1e-12);
        }
    }

    @Test
    void startsCloseToItsOwnPriorAndLearnsItsTrueTastesFromExperience()
    {
        final Makeup truth = Makeup.founder(ALICE);
        final Personality p = Personality.of(ALICE);
        final PreferenceNet net = PreferenceNet.create(ALICE, truth, p);
        final double before = meanError(net, truth, p, 99);
        // a hunch is noisy but not random: the starting network already roughly knows the citizen
        assertTrue(before < 0.25, "starting error " + before);

        final SplittableRandom r = new SplittableRandom(7);
        for (int day = 0; day < 120; day++)
        {
            final WorkDay d = PreferenceNet.randomDay(r);
            net.learn(d, Satisfaction.felt(truth, p, d, r), 1.0);
        }
        final double after = meanError(net, truth, p, 99);
        assertTrue(after < before, "error should fall with experience: " + before + " -> " + after);
    }

    @Test
    void savesAndLoads()
    {
        final Makeup m = Makeup.founder(ALICE);
        final Personality p = Personality.of(ALICE);
        final PreferenceNet net = PreferenceNet.create(ALICE, m, p);
        final SplittableRandom r = new SplittableRandom(3);
        for (int i = 0; i < 10; i++)
        {
            final WorkDay d = PreferenceNet.randomDay(r);
            net.learn(d, Satisfaction.felt(m, p, d, r), 1.0);
        }
        final PreferenceNet loaded = PreferenceNet.fromBytes(net.toBytes(), PreferenceNet.anchorFor(ALICE, m, p));
        assertEquals(net.days(), loaded.days());
        final SplittableRandom q = new SplittableRandom(4);
        for (int i = 0; i < 20; i++)
        {
            final WorkDay d = PreferenceNet.randomDay(q);
            assertEquals(net.predict(d), loaded.predict(d), 1e-9);
        }
    }

    @Test
    void childrenInheritHalfFromTheirParents()
    {
        final UUID child = new UUID(42, 43);
        final Makeup a = Makeup.founder(new UUID(1, 2));
        final Makeup b = Makeup.founder(new UUID(3, 4));
        final Makeup own = Makeup.founder(child);
        final Makeup kid = Makeup.inherit(child, a, b);
        for (final Calling c : Calling.values())
        {
            final double expected = 0.5 * (a.enjoyment(c) + b.enjoyment(c)) / 2 + 0.5 * own.enjoyment(c);
            assertEquals(expected, kid.enjoyment(c), 1e-9);
        }
        assertEquals(own, Makeup.inherit(child, null, null));
    }

    @Test
    void foundersHaveOneStrongCalling()
    {
        int strong = 0;
        for (int i = 0; i < 200; i++)
        {
            final Makeup m = Makeup.founder(new UUID(i * 31L, i * 17L + 5));
            if (m.enjoyment(m.top()) >= 0.6)
            {
                strong++;
            }
            for (final Calling c : Calling.values())
            {
                assertTrue(m.enjoyment(c) >= 0 && m.enjoyment(c) <= 1);
            }
        }
        assertTrue(strong > 190, "nearly every founder should have a calling it loves: " + strong);
    }
}
