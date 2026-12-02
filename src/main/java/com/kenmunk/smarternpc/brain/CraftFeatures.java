package com.kenmunk.smarternpc.brain;

/**
 * Feature layout (version 2: adds note evidence) for the craft-or-acquire decision, plus the hand-tuned heuristic prior.
 * <p>
 * Changing the layout means bumping {@link #VERSION}; the saved brain is then reset because old weights
 * would read the wrong inputs.
 */
public final class CraftFeatures
{
    public static final int VERSION = 2;
    public static final int SIZE = 18;

    private static final int BIAS = 0;
    private static final int IS_LEARN = 1;
    private static final int CURIOSITY = 2;
    private static final int DILIGENCE = 3;
    private static final int HELPFULNESS = 4;
    private static final int CONSERVATISM = 5;
    private static final int COVERAGE = 6;
    private static final int FREE_SLOTS_AFTER = 7;
    private static final int BUILDING_LEVEL = 8;
    private static final int OWN_BUILDING_NEED = 9;
    private static final int NEED_AGE = 10;
    private static final int WAREHOUSE_HAS_OUTPUT = 11;
    private static final int REQUEST_SIZE = 12;
    private static final int INPUT_VARIETY = 13;
    private static final int NEEDS_TOOL = 14;
    private static final int DEMAND = 15;
    private static final int NOTE_OUTCOME = 16;
    private static final int NOTE_COUNT = 17;

    private CraftFeatures()
    {
    }

    /** Facts about one option. The colony layer fills these in from MineColonies state. */
    public record Facts(
        boolean learn,
        Personality personality,
        double ingredientCoverage,   // 0..1: share of ingredients on hand (best LEARN option, for DEFER)
        double freeSlotsAfter,       // 0..1: free recipe slots left after learning (1 for DEFER)
        int buildingLevel,
        boolean ownBuildingNeed,     // the need came from the decider's own building
        double needAgeMinutes,
        double warehouseOutputShare, // 0..1: share of the requested amount already in the warehouse
        int requestCount,
        int distinctInputs,
        boolean needsTool,
        int openNeedsForSameItem,
        double noteOutcome,          // -1..1: what the decider's notes say about recipes for this item (0 = nothing known)
        int noteCount)               // how many notes the decider has read about this item
    {
    }

    public static double[] encode(final Facts f)
    {
        final double[] x = new double[SIZE];
        x[BIAS] = 1.0;
        x[IS_LEARN] = f.learn ? 1.0 : 0.0;
        x[CURIOSITY] = f.personality.curiosity();
        x[DILIGENCE] = f.personality.diligence();
        x[HELPFULNESS] = f.personality.helpfulness();
        x[CONSERVATISM] = f.personality.conservatism();
        x[COVERAGE] = clamp01(f.ingredientCoverage);
        x[FREE_SLOTS_AFTER] = clamp01(f.freeSlotsAfter);
        x[BUILDING_LEVEL] = clamp01(f.buildingLevel / 5.0);
        x[OWN_BUILDING_NEED] = f.ownBuildingNeed ? 1.0 : 0.0;
        x[NEED_AGE] = clamp01(Math.log1p(Math.max(0, f.needAgeMinutes)) / 6.0);
        x[WAREHOUSE_HAS_OUTPUT] = clamp01(f.warehouseOutputShare);
        x[REQUEST_SIZE] = clamp01(Math.log1p(Math.max(0, f.requestCount)) / 5.0);
        x[INPUT_VARIETY] = clamp01(f.distinctInputs / 9.0);
        x[NEEDS_TOOL] = f.needsTool ? 1.0 : 0.0;
        x[DEMAND] = clamp01(f.openNeedsForSameItem / 5.0);
        x[NOTE_OUTCOME] = clamp01((Math.max(-1, Math.min(1, f.noteOutcome)) + 1.0) / 2.0);
        x[NOTE_COUNT] = clamp01(Math.log1p(Math.max(0, f.noteCount)) / 3.0);
        return x;
    }

    /**
     * Hand-tuned expected reward. The network starts at zero and learns corrections on top of this, so it
     * only needs to be roughly sensible.
     */
    public static double heuristic(final Facts f)
    {
        final Personality p = f.personality;
        if (!f.learn)
        {
            // DEFER: good when the warehouse can probably cover it, or when no learning option is feasible.
            return 0.30
                + 0.25 * p.conservatism()
                + 0.40 * clamp01(f.warehouseOutputShare)
                - 0.35 * clamp01(f.ingredientCoverage)
                - 0.10 * clampSigned(f.noteOutcome);
        }
        return 0.10
            + 0.60 * clamp01(f.ingredientCoverage)
            + 0.20 * clamp01(f.freeSlotsAfter)
            + (f.ownBuildingNeed ? 0.15 : 0.15 * p.helpfulness())
            + 0.10 * p.diligence()
            + 0.05 * p.curiosity()
            - 0.25 * p.conservatism()
            - (f.needsTool ? 0.15 : 0.0)
            + 0.10 * clamp01(f.openNeedsForSameItem / 3.0)
            + 0.25 * clampSigned(f.noteOutcome);
    }

    private static double clampSigned(final double v)
    {
        return Math.max(-1.0, Math.min(1.0, v));
    }

    private static double clamp01(final double v)
    {
        return Math.max(0.0, Math.min(1.0, v));
    }
}
