package com.kenmunk.smarternpc.brain;

/**
 * Feature layout and heuristic prior of the shared career brain (Feature 2): what a citizen does about its
 * preferences. The preferences themselves come from the citizen's own {@link PreferenceNet}.
 */
public final class CareerFeatures
{
    public static final int VERSION = 1;

    public enum Option
    {
        /** Keep the current master, job, or idleness. */
        STAY,
        /** Apprentice under a (new) master. */
        APPRENTICE,
        /** Take (apply for) an open job. */
        TAKE,
        /** Complain and look for a transfer. */
        SEEK,
        /** Give notice. */
        QUIT,
        /** Jobless and not apprenticing. */
        IDLE,
        /** Day labor on a builder's crew (Feature 3). */
        JOIN_CREW
    }

    private static final int OPTIONS = Option.values().length;
    public static final int SIZE = OPTIONS + 4 + 1 + 4 + 5 + 6 + 1 + 4 + 5 + 2;

    /**
     * @param pref           the citizen's stored preference for this option (its network's rating)
     * @param confidence     how much experience backs it (0..1)
     * @param aptitude       skill percentile for the target job (0..1)
     * @param parentTrade    the target is a parent's trade
     * @param masterIsParent the master is a parent (APPRENTICE)
     * @param masterAffinity affinity with the master (0..1)
     * @param masterSkill    the master's level in the job's primary skill (0..1)
     * @param masterLoad     the master's apprentices / max (0..1)
     * @param masterOwnPref  the master's preference for its own job (0..1)
     * @param employed       the citizen holds a job now
     * @param currentPref    preference for what it does now
     * @param currentConf    confidence for that
     * @param daysInRole     days in the current role
     * @param trend          last 3 days minus overall mean
     * @param switches       moves made so far
     * @param callingGap     preference[calling] − preference[current]
     * @param leavesHutEmpty leaving would empty a hut
     * @param manualHut      the hut is under manual hiring
     * @param competitors    other applicants for the slot
     * @param slotOpenDays   days the slot has been open
     * @param goodwill       0..1
     * @param happiness      MineColonies happiness, 0..1
     * @param promise        an open player promise
     * @param stage          discontent stage (0..3)
     * @param timesRetained  times paid to stay
     * @param joblessShare   share of the colony's adults who are jobless
     * @param slotsPerJobless open slots per jobless adult
     */
    public record Facts(Option option, Personality p, double baselineMood,
                        double pref, double confidence, double aptitude, boolean parentTrade,
                        boolean masterIsParent, double masterAffinity, double masterSkill, double masterLoad, double masterOwnPref,
                        boolean employed, double currentPref, double currentConf, double daysInRole, double trend, int switches,
                        double callingGap,
                        boolean leavesHutEmpty, boolean manualHut, int competitors, double slotOpenDays,
                        double goodwill, double happiness, boolean promise, int stage, int timesRetained,
                        double joblessShare, double slotsPerJobless)
    {
    }

    private CareerFeatures()
    {
    }

    public static double[] encode(final Facts f)
    {
        final double[] x = new double[SIZE];
        x[f.option.ordinal()] = 1;
        int i = OPTIONS;
        x[i++] = f.p.curiosity();
        x[i++] = f.p.diligence();
        x[i++] = f.p.helpfulness();
        x[i++] = f.p.conservatism();
        x[i++] = c01(f.baselineMood);
        x[i++] = c01(f.pref);
        x[i++] = c01(f.confidence);
        x[i++] = c01(f.aptitude);
        x[i++] = f.parentTrade ? 1 : 0;
        x[i++] = f.masterIsParent ? 1 : 0;
        x[i++] = c01(f.masterAffinity);
        x[i++] = c01(f.masterSkill);
        x[i++] = c01(f.masterLoad);
        x[i++] = c01(f.masterOwnPref);
        x[i++] = f.employed ? 1 : 0;
        x[i++] = c01(f.currentPref);
        x[i++] = c01(f.currentConf);
        x[i++] = c01(Math.log1p(Math.max(0, f.daysInRole)) / Math.log(31));
        x[i++] = Math.max(-1, Math.min(1, f.trend));
        x[i++] = c01(f.switches / 4.0);
        x[i++] = Math.max(-1, Math.min(1, f.callingGap));
        x[i++] = f.leavesHutEmpty ? 1 : 0;
        x[i++] = f.manualHut ? 1 : 0;
        x[i++] = c01(f.competitors / 4.0);
        x[i++] = c01(f.slotOpenDays / 3.0);
        x[i++] = c01(f.goodwill);
        x[i++] = c01(f.happiness);
        x[i++] = f.promise ? 1 : 0;
        x[i++] = c01(f.stage / 3.0);
        x[i++] = c01(f.timesRetained / 3.0);
        x[i++] = c01(f.joblessShare);
        x[i] = c01(f.slotsPerJobless);
        return x;
    }

    public static double heuristic(final Facts f)
    {
        final Personality p = f.p;
        final double explore = 0.15 * p.curiosity() * (1 - f.confidence);
        return switch (f.option)
        {
            case STAY -> 0.8 * f.currentPref + 0.15 * p.conservatism() + 0.05 * p.diligence() + 0.05 * c01(f.daysInRole / 10.0)
                + 0.05 * Math.min(0, f.trend);
            case APPRENTICE -> 0.7 * f.pref + 0.15 * f.aptitude + (f.masterIsParent ? 0.12 : 0) + 0.08 * (f.masterAffinity - 0.5)
                + 0.05 * f.masterSkill - 0.1 * f.masterLoad + 0.05 * (f.masterOwnPref - 0.5) + explore - 0.03 * f.switches;
            case TAKE -> 0.75 * f.pref + 0.25 * f.aptitude + 0.12 - 0.04 * f.competitors + explore
                - (f.employed ? 0.10 + 0.15 * p.conservatism() : 0);
            case SEEK -> f.callingGap - 0.15 + 0.10 * (1 - p.conservatism()) + 0.05 * f.stage + f.currentPref * 0.2 - 0.1;
            case QUIT -> 1.4 * f.callingGap - 0.5 - 0.2 * p.diligence() - 0.2 * p.conservatism() - (f.leavesHutEmpty ? 0.3 : 0)
                - (f.manualHut ? 0.4 : 0) - (f.promise ? 0.2 : 0) + 0.05 * f.stage;
            case IDLE -> 0.05 + 0.05 * p.conservatism();
            case JOIN_CREW -> 0.6 * f.pref + 0.1 * p.helpfulness() + 0.1 * p.diligence() + 0.05;
        };
    }

    private static double c01(final double v)
    {
        return Math.max(0, Math.min(1, v));
    }
}
