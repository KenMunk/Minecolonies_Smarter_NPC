package com.kenmunk.smarternpc.brain;

/**
 * Feature layout and heuristic prior of the contractor brain (Feature 3): should a builder hire a crew, and how big?
 */
public final class CrewFeatures
{
    public static final int VERSION = 1;
    public static final int MAX_CREW = 3;
    /** crew size one-hot, personality, skill/remaining/size, order type one-hot, then 9 scalars. */
    public static final int SIZE = (MAX_CREW + 1) + 4 + 3 + 4 + 9;

    /**
     * @param k              crew size of this option (0 = no crew)
     * @param builderSkill   the builder's primary skill level / 99
     * @param remaining      resources still needed, as a share of the work order (0..1)
     * @param orderSize      the work order's total resources
     * @param materialsReady share of needed resources in or on the way
     * @param orderType      0 build, 1 upgrade, 2 repair, 3 removal
     * @param backlog        other work orders waiting at this hut
     * @param contribution   summed crew contribution of the k chosen
     * @param maxSpeedup     cap on the crew multiplier
     * @param travelerShare  share of the k who are travelers
     * @param meanAffinity   mean affinity of the k with the builder
     * @param wagePerDay     tier-weighted wage per day, normalized (0..1)
     * @param wageStock      share of a day's wages the warehouse already holds (0..1)
     * @param payReliability share of past wage requests that were filled (0.5 = no history)
     * @param joblessShare   share of the colony's adults who are jobless
     */
    public record Facts(int k, Personality p, double builderSkill, double remaining, int orderSize, double materialsReady, int orderType,
                        int backlog, double contribution, double maxSpeedup, double travelerShare, double meanAffinity, double wagePerDay,
                        double wageStock, double payReliability, double joblessShare)
    {
    }

    private CrewFeatures()
    {
    }

    public static double[] encode(final Facts f)
    {
        final double[] x = new double[SIZE];
        x[Math.max(0, Math.min(MAX_CREW, f.k))] = 1;
        int i = MAX_CREW + 1;
        x[i++] = f.p.curiosity();
        x[i++] = f.p.diligence();
        x[i++] = f.p.helpfulness();
        x[i++] = f.p.conservatism();
        x[i++] = c01(f.builderSkill);
        x[i++] = c01(f.remaining);
        x[i++] = c01(Math.log1p(f.orderSize) / Math.log(20001));
        x[i + Math.max(0, Math.min(3, f.orderType))] = 1;
        i += 4;
        x[i++] = c01(f.backlog / 4.0);
        x[i++] = c01(f.contribution / 2.0);
        x[i++] = c01((f.maxSpeedup - 1) / 2.0);
        x[i++] = c01(f.travelerShare);
        x[i++] = c01(f.meanAffinity);
        x[i++] = c01(f.wagePerDay);
        x[i++] = c01(f.wageStock);
        x[i++] = c01(f.payReliability);
        x[i] = c01(f.joblessShare);
        return x;
    }

    /** Ticks saved (as a share of the remaining build) against wages. */
    public static double heuristic(final Facts f)
    {
        if (f.k <= 0)
        {
            return 0.05 * f.p.conservatism();
        }
        final double speedup = Math.min(f.maxSpeedup, 1 + f.contribution);
        final double saved = 1 - 1 / speedup;
        final double size = c01(Math.log1p(f.orderSize) / Math.log(10001));
        return 0.9 * saved * c01(f.remaining) * size * f.materialsReady
            - 0.5 * f.wagePerDay * (1 - 0.5 * f.wageStock)
            - 0.4 * (0.5 - Math.min(0.5, f.payReliability))
            + 0.10 * f.joblessShare
            + 0.05 * (f.meanAffinity - 0.5)
            - 0.05 * f.p.conservatism() * f.k;
    }

    private static double c01(final double v)
    {
        return Math.max(0, Math.min(1, v));
    }
}
