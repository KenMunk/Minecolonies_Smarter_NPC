package com.kenmunk.smarternpc.brain;

/**
 * Feature layout and heuristic prior of the captain brain (Feature 4): how many jobless adults and how many travelers a
 * guard calls up during a raid.
 */
public final class MusterFeatures
{
    public static final int VERSION = 1;
    public static final int SIZE = 2 + 4 + 3 + 2 + 4 + 3 + 2 + 3 + 3;

    /**
     * @param jobless        jobless adults called in this option
     * @param travelers      travelers enlisted in this option
     * @param maxPerGuard    cap on j + t
     * @param guardType      0 knight, 1 ranger, 2 druid
     * @param guardSkill     the guard's primary skill / 99
     * @param guardHealth    health share
     * @param raidersAlive   raiders in the colony
     * @param raidersNear    raiders near this guard's post
     * @param guards         guards in the colony
     * @param guardsNear     guards near this post
     * @param militiaSkill   mean combat skill of the chosen jobless (0..1)
     * @param weaponQuality  mean attack damage of the weapons they'd draw, normalized (0..1)
     * @param meanAffinity   mean affinity with the guard
     * @param payCost        tier-weighted hazard pay, normalized (0..1)
     * @param weaponsInStock weapons in the warehouse, normalized (0..1)
     * @param pastDeaths     militia deaths per past muster (0..1)
     * @param pastLost       weapons lost per past muster (0..1)
     * @param pastUnpaid     share of past hazard pay left unpaid
     * @param joblessShare   share of adults jobless
     * @param homesNear      share of homes near the raid
     * @param travelersHere  travelers at the tavern, normalized
     */
    public record Facts(int jobless, int travelers, int maxPerGuard, Personality p, int guardType, double guardSkill, double guardHealth,
                        int raidersAlive, int raidersNear, int guards, int guardsNear, double militiaSkill, double weaponQuality,
                        double meanAffinity, double payCost, double weaponsInStock, double pastDeaths, double pastLost, double pastUnpaid,
                        double joblessShare, double homesNear, double travelersHere)
    {
    }

    private MusterFeatures()
    {
    }

    public static double[] encode(final Facts f)
    {
        final double[] x = new double[SIZE];
        int i = 0;
        x[i++] = c01(f.jobless / 2.0);
        x[i++] = c01(f.travelers / 2.0);
        x[i++] = f.p.curiosity();
        x[i++] = f.p.diligence();
        x[i++] = f.p.helpfulness();
        x[i++] = f.p.conservatism();
        x[i + Math.max(0, Math.min(2, f.guardType))] = 1;
        i += 3;
        x[i++] = c01(f.guardSkill);
        x[i++] = c01(f.guardHealth);
        x[i++] = c01(f.raidersAlive / 20.0);
        x[i++] = c01(f.raidersNear / 10.0);
        x[i++] = c01(f.guards / 10.0);
        x[i++] = c01(f.guardsNear / 5.0);
        x[i++] = c01(f.militiaSkill);
        x[i++] = c01(f.weaponQuality);
        x[i++] = c01(f.meanAffinity);
        x[i++] = c01(f.payCost);
        x[i++] = c01(f.weaponsInStock);
        x[i++] = c01(f.pastDeaths);
        x[i++] = c01(f.pastLost);
        x[i++] = c01(f.pastUnpaid);
        x[i++] = c01(f.joblessShare);
        x[i++] = c01(f.homesNear);
        x[i] = c01(f.travelersHere);
        return x;
    }

    public static double heuristic(final Facts f)
    {
        final int n = f.jobless + f.travelers;
        if (n == 0)
        {
            return 0.10 * f.p.conservatism();
        }
        final double threat = c01((f.raidersNear - f.guardsNear + 1) / 4.0);
        final double joblessValue = f.jobless * (0.5 * f.weaponQuality + 0.5 * f.militiaSkill) * 0.35;
        final double travelerValue = f.travelers * 0.45;
        final double risk = f.jobless * (0.10 + 0.25 * f.pastDeaths) * (1 - 0.5 * f.weaponQuality);
        return threat * (joblessValue + travelerValue)
            - risk
            - 0.25 * f.payCost
            - 0.25 * f.pastUnpaid
            - 0.05 * f.pastLost * f.jobless
            + 0.10 * f.homesNear
            - 0.05 * f.p.conservatism() * n;
    }

    private static double c01(final double v)
    {
        return Math.max(0, Math.min(1, v));
    }
}
