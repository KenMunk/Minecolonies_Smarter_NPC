package com.kenmunk.smarternpc.brain;

/**
 * Feature layout and heuristic prior for the mass-demand decision: when colonists share a need the player hasn't
 * met, each one weighs whether to keep waiting, sign a petition, or take to the streets in protest.
 * <p>
 * Plain Java, so it is unit-testable. Like the craft brain, the network learns a residual on top of
 * {@link #heuristic(Facts)}.
 */
public final class GrievanceFeatures
{
    public static final int VERSION = 1;

    public enum Option
    {
        /** Keep waiting patiently. */
        STAY,
        /** Sign a petition on the Need Board and ask the player in chat. */
        PETITION,
        /** Pick up torches and signs and gather around the player to demand the need be met. */
        PROTEST
    }

    private static final int OPTIONS = Option.values().length;
    public static final int SIZE = OPTIONS + 4 + 12;

    /**
     * @param sessionsUnfilled server sessions (world loads) the need has stayed unmet
     * @param daysUnfilled     in-game days it has stayed unmet
     * @param shared           how many colonists share the grievance
     * @param colonyShare      shared / colony population
     * @param directlyAffected the colonist (or its hut) made one of the requests
     * @param goodwill         how appreciated the colonist feels (0..1)
     * @param happiness        MineColonies happiness scaled to 0..1
     * @param petitioned       a petition for this grievance is already up
     * @param protests         protests held for it so far
     * @param brokenPromises   promises the player made about it and didn't keep
     * @param protestSuccess   share of the colony's past protests that got their need met (0.5 = no history)
     * @param playerPresent    a colony member is online and inside the colony
     */
    public record Facts(Option option, Personality p, int sessionsUnfilled, double daysUnfilled, int shared, double colonyShare,
                        boolean directlyAffected, double goodwill, double happiness, boolean petitioned, int protests, int brokenPromises,
                        double protestSuccess, boolean playerPresent)
    {
    }

    private GrievanceFeatures()
    {
    }

    public static double[] encode(final Facts f)
    {
        final double[] x = new double[SIZE];
        x[f.option.ordinal()] = 1.0;
        int i = OPTIONS;
        x[i++] = f.p.curiosity();
        x[i++] = f.p.diligence();
        x[i++] = f.p.helpfulness();
        x[i++] = f.p.conservatism();
        x[i++] = clamp01(f.sessionsUnfilled / 4.0);
        x[i++] = clamp01(f.daysUnfilled / 7.0);
        x[i++] = clamp01(Math.log1p(Math.max(0, f.shared - 1)) / 2.5);
        x[i++] = clamp01(f.colonyShare);
        x[i++] = f.directlyAffected ? 1 : 0;
        x[i++] = clamp01(f.goodwill);
        x[i++] = clamp01(f.happiness);
        x[i++] = f.petitioned ? 1 : 0;
        x[i++] = clamp01(f.protests / 3.0);
        x[i++] = clamp01(f.brokenPromises / 2.0);
        x[i++] = clamp01(f.protestSuccess);
        x[i] = f.playerPresent ? 1 : 0;
        return x;
    }

    /** How much the grievance weighs on this colonist, roughly 0..1. */
    public static double pressure(final Facts f)
    {
        return 0.35 * clamp01(f.sessionsUnfilled / 3.0)
            + 0.25 * clamp01(f.daysUnfilled / 5.0)
            + 0.20 * clamp01((f.shared - 1) / 5.0)
            + 0.10 * clamp01(f.colonyShare)
            + (f.directlyAffected ? 0.10 : 0.0)
            + 0.25 * clamp01(f.brokenPromises / 2.0)
            - 0.35 * clamp01(f.goodwill)
            - 0.25 * (clamp01(f.happiness) - 0.5);
    }

    public static double heuristic(final Facts f)
    {
        final double pressure = pressure(f);
        final Personality p = f.p;
        return switch (f.option)
        {
            case STAY -> 0.30 - pressure + 0.20 * p.conservatism() + 0.10 * p.diligence();
            case PETITION -> pressure - 0.10 + 0.10 * p.helpfulness() - (f.petitioned ? 0.05 : 0.0);
            case PROTEST -> 1.3 * pressure - 0.45 - 0.30 * p.conservatism() - 0.20 * p.helpfulness()
                + 0.25 * (clamp01(f.protestSuccess) - 0.5) + (f.petitioned ? 0.10 : -0.50) + (f.playerPresent ? 0.0 : -0.30);
        };
    }

    private static double clamp01(final double v)
    {
        return Math.max(0, Math.min(1, v));
    }
}
