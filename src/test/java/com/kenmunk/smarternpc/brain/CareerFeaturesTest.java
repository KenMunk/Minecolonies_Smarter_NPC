package com.kenmunk.smarternpc.brain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Encoders, heuristics and pricing for Features 2–4, plus a hiring simulation. */
class CareerFeaturesTest
{
    private static final Personality AVERAGE = new Personality(0.5, 0.5, 0.5, 0.5);

    private static CareerFeatures.Facts career(final CareerFeatures.Option o, final double pref, final double current, final double gap)
    {
        return new CareerFeatures.Facts(o, AVERAGE, 0.5, pref, 0.3, 0.5, false, false, 0.5, 0.3, 0, 0.5, true, current, 0.5, 5, 0, 0, gap,
            false, false, 0, 0, 0.2, 0.5, false, 0, 0, 0.3, 0.5);
    }

    @Test
    void encodersMatchTheirDeclaredSizes()
    {
        assertEquals(CareerFeatures.SIZE, CareerFeatures.encode(career(CareerFeatures.Option.TAKE, 0.7, 0.3, 0.4)).length);
        assertEquals(CrewFeatures.SIZE, CrewFeatures.encode(crew(2, 0.6, 1.0, 0.2, 0.9)).length);
        assertEquals(MusterFeatures.SIZE, MusterFeatures.encode(muster(1, 1, 6, 1)).length);
        assertEquals(WorkDay.SIZE, new WorkDay(Calling.HERDS, true, 0.5, 0.5, false, 3, 0.5, 1, 1, 0.1, 0, 0.2, 0).encode().length);
        for (final double v : CareerFeatures.encode(career(CareerFeatures.Option.QUIT, 0.2, 0.2, 0.6)))
        {
            assertTrue(v >= -1 && v <= 1);
        }
    }

    @Test
    void quittingGrowsWithTheGapBetweenCallingAndJob()
    {
        final double small = CareerFeatures.heuristic(career(CareerFeatures.Option.QUIT, 0.3, 0.3, 0.1));
        final double large = CareerFeatures.heuristic(career(CareerFeatures.Option.QUIT, 0.2, 0.2, 0.7));
        assertTrue(large > small);
        // a content worker stays rather than quits
        assertTrue(CareerFeatures.heuristic(career(CareerFeatures.Option.STAY, 0.7, 0.7, 0.0))
            > CareerFeatures.heuristic(career(CareerFeatures.Option.QUIT, 0.7, 0.7, 0.0)));
    }

    @Test
    void aJobYouWouldLoveBeatsStayingIdle()
    {
        final CareerFeatures.Facts take = new CareerFeatures.Facts(CareerFeatures.Option.TAKE, AVERAGE, 0.5, 0.8, 0.2, 0.6, false, false, 0.5, 0, 0,
            0.5, false, 0.3, 0, 3, 0, 0, 0.5, false, false, 0, 0, 0.2, 0.5, false, 0, 0, 0.3, 0.5);
        final CareerFeatures.Facts idle = new CareerFeatures.Facts(CareerFeatures.Option.IDLE, AVERAGE, 0.5, 0.3, 0, 0.5, false, false, 0.5, 0, 0,
            0.5, false, 0.3, 0, 3, 0, 0, 0.5, false, false, 0, 0, 0.2, 0.5, false, 0, 0, 0.3, 0.5);
        assertTrue(CareerFeatures.heuristic(take) > CareerFeatures.heuristic(idle));
    }

    private static CrewFeatures.Facts crew(final int k, final double contribution, final double ready, final double wage, final double reliability)
    {
        return new CrewFeatures.Facts(k, AVERAGE, 0.4, 0.8, 4000, ready, 0, 0, contribution, 2.0, 0, 0.5, wage, 0.5, reliability, 0.4);
    }

    @Test
    void aCrewPaysOffOnABigReadyJobButNotWhenWagesGoUnpaid()
    {
        assertTrue(CrewFeatures.heuristic(crew(2, 0.7, 1.0, 0.1, 0.9)) > CrewFeatures.heuristic(crew(0, 0, 1.0, 0, 0.9)));
        assertTrue(CrewFeatures.heuristic(crew(2, 0.7, 1.0, 0.1, 0.0)) < CrewFeatures.heuristic(crew(2, 0.7, 1.0, 0.1, 0.9)));
    }

    private static MusterFeatures.Facts muster(final int j, final int t, final int raidersNear, final int guardsNear)
    {
        return new MusterFeatures.Facts(j, t, 2, AVERAGE, 0, 0.4, 1.0, 10, raidersNear, 3, guardsNear, 0.4, 0.6, 0.5, 0.2, 0.5, 0, 0, 0, 0.3, 0.5,
            0.5);
    }

    @Test
    void guardsCallMilitiaWhenOutnumbered()
    {
        assertTrue(MusterFeatures.heuristic(muster(1, 1, 8, 1)) > MusterFeatures.heuristic(muster(0, 0, 8, 1)));
        assertTrue(MusterFeatures.heuristic(muster(0, 0, 0, 3)) > MusterFeatures.heuristic(muster(2, 0, 0, 3)));
    }

    @Test
    void pricesFollowMineColoniesRecruitTiers()
    {
        assertEquals(1, Pricing.tierForLevel(10));
        assertEquals(1, Pricing.tierForLevel(15));
        assertEquals(8, Pricing.tierForLevel(47)); // 15 + 8²/2
        assertEquals(9, Pricing.tierForLevel(99));
        assertEquals(25, Pricing.recruitCount(5));
        assertEquals(3, Pricing.share(5, 0.1));
        assertEquals(1, Pricing.share(9, 0.1));
        // unhappy and paid before costs more; appreciated costs less
        assertTrue(Pricing.retentionTier(40, 0.5, 1, 0.0) > Pricing.retentionTier(40, 0.1, 0, 0.0));
        assertTrue(Pricing.retentionTier(40, 0.1, 0, 0.8) < Pricing.retentionTier(40, 0.1, 0, 0.0));
    }

    /** Hiring by the citizens' own (unexperienced) preference networks beats MineColonies' list order. */
    @Test
    void hiringByFitBeatsListOrder()
    {
        final int citizens = 40;
        final int slots = 15;
        final List<UUID> ids = new ArrayList<>();
        final List<Makeup> makeups = new ArrayList<>();
        final List<PreferenceNet> nets = new ArrayList<>();
        for (int i = 0; i < citizens; i++)
        {
            final UUID u = new UUID(1000L + i * 7919L, 77L * i + 3);
            ids.add(u);
            makeups.add(Makeup.founder(u));
            nets.add(PreferenceNet.create(u, makeups.get(i), Personality.of(u)));
        }
        final Calling[] slotCallings = new Calling[slots];
        for (int s = 0; s < slots; s++)
        {
            slotCallings[s] = Calling.values()[(s * 5) % Calling.COUNT];
        }
        // MineColonies: the first jobless adult in the list gets each slot
        double listOrder = 0;
        for (int s = 0; s < slots; s++)
        {
            listOrder += makeups.get(s).enjoyment(slotCallings[s]);
        }
        // by fit: each slot goes to the remaining citizen who rates that calling highest
        final boolean[] taken = new boolean[citizens];
        double byFit = 0;
        for (int s = 0; s < slots; s++)
        {
            int best = -1;
            double bestPref = -1;
            for (int i = 0; i < citizens; i++)
            {
                if (taken[i])
                {
                    continue;
                }
                final double pref = nets.get(i).predict(new WorkDay(slotCallings[s], false, 0.5, 0.5, false, 0, 0.5, 0, 0, 0.1, 0, 0, 0));
                if (pref > bestPref)
                {
                    bestPref = pref;
                    best = i;
                }
            }
            taken[best] = true;
            byFit += makeups.get(best).enjoyment(slotCallings[s]);
        }
        listOrder /= slots;
        byFit /= slots;
        assertTrue(byFit > listOrder + 0.05, "true enjoyment, list order " + listOrder + " vs by fit " + byFit);
    }
}
