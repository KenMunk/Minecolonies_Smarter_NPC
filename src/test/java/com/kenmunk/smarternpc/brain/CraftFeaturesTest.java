package com.kenmunk.smarternpc.brain;

import com.kenmunk.smarternpc.board.TextLayout;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CraftFeaturesTest
{
    private static final Personality MID = new Personality(0.5, 0.5, 0.5, 0.5);

    private static CraftFeatures.Facts learn(final double coverage)
    {
        return new CraftFeatures.Facts(true, MID, coverage, 0.5, 2, true, 5, 0, 32, 2, false, 1, 0, 0);
    }

    @Test
    void encodingHasFixedSizeAndBoundedValues()
    {
        final double[] x = CraftFeatures.encode(new CraftFeatures.Facts(true, MID, 7, -3, 99, false, 1e9, 2, 100000, 50, true, 40, -7, 9999));
        assertEquals(CraftFeatures.SIZE, x.length);
        for (final double v : x)
        {
            assertTrue(v >= 0 && v <= 1, "feature out of [0,1]: " + v);
        }
    }

    @Test
    void heuristicPrefersLearningWhenIngredientsAreOnHand()
    {
        final CraftFeatures.Facts defer = new CraftFeatures.Facts(false, MID, 1.0, 1.0, 2, true, 5, 0, 32, 0, false, 1, 0, 0);
        assertTrue(CraftFeatures.heuristic(learn(1.0)) > CraftFeatures.heuristic(defer));
        final CraftFeatures.Facts deferNothingOnHand = new CraftFeatures.Facts(false, MID, 0.0, 1.0, 2, true, 5, 0, 32, 0, false, 1, 0, 0);
        assertTrue(CraftFeatures.heuristic(learn(0.0)) < CraftFeatures.heuristic(deferNothingOnHand));
    }

    @Test
    void badNotesMakeLearningLessAttractive()
    {
        final CraftFeatures.Facts noNotes = learn(0.8);
        final CraftFeatures.Facts failedBefore = new CraftFeatures.Facts(true, MID, 0.8, 0.5, 2, true, 5, 0, 32, 2, false, 1, -1, 2);
        final CraftFeatures.Facts workedBefore = new CraftFeatures.Facts(true, MID, 0.8, 0.5, 2, true, 5, 0, 32, 2, false, 1, 1, 2);
        assertTrue(CraftFeatures.heuristic(failedBefore) < CraftFeatures.heuristic(noNotes));
        assertTrue(CraftFeatures.heuristic(workedBefore) > CraftFeatures.heuristic(noNotes));
    }

    @Test
    void personalityIsStablePerCitizenAndInRange()
    {
        final UUID id = UUID.randomUUID();
        assertEquals(Personality.of(id), Personality.of(id));
        final Personality p = Personality.of(id);
        assertTrue(p.temperature() > 0);
        for (final double t : new double[] {p.curiosity(), p.diligence(), p.helpfulness(), p.conservatism()})
        {
            assertTrue(t >= 0 && t <= 1);
        }
    }

    @Test
    void signTextWrapsWithinSignWidth()
    {
        final List<String> lines = TextLayout.wrap("32 Polished Blackstone Brick Slab", 15, 2);
        assertEquals(2, lines.size());
        lines.forEach(l -> assertTrue(l.length() <= 15, "too long: " + l));
        assertEquals("32 Polished", lines.get(0));
        assertEquals(List.of("32 Oak Planks", ""), TextLayout.wrap("32 Oak Planks", 15, 2));
    }
}
