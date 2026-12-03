package com.kenmunk.smarternpc.brain;

/**
 * One trade in one situation, as a citizen experiences it (or imagines it): the inputs of its personal
 * {@link PreferenceNet} and of the {@link Satisfaction} formula.
 *
 * @param calling      the trade's calling
 * @param apprentice   as an apprentice rather than the job holder
 * @param aptitude     the citizen's skill in the job's primary/secondary skills, as a colony percentile (0..1)
 * @param affinity     affinity with the master or co-workers there (0..1, 0.5 = strangers)
 * @param familyThere  family works there
 * @param daysInTrade  days the citizen has spent at this trade
 * @param recentMean   mean of its last days at this trade (0.5 if none)
 * @param levelsGained skill levels gained at this trade
 * @param thanksThere  thanks received while at this trade
 * @param idleShare    share of the time the work (or the master) stood idle
 * @param moodDelta    today's happiness minus baseline mood (0 when stating preferences)
 * @param goodwill     how appreciated the citizen feels (0..1)
 * @param retention    the fading "paid to stay" bonus (0..1)
 */
public record WorkDay(Calling calling, boolean apprentice, double aptitude, double affinity, boolean familyThere, double daysInTrade,
                      double recentMean, double levelsGained, double thanksThere, double idleShare, double moodDelta, double goodwill,
                      double retention)
{
    public static final int SIZE = Calling.COUNT + 13;

    public double novelty()
    {
        return 1.0 / (1.0 + Math.max(0, daysInTrade) / 5.0);
    }

    public double[] encode()
    {
        final double[] x = new double[SIZE];
        x[calling.ordinal()] = 1.0;
        int i = Calling.COUNT;
        x[i++] = apprentice ? 1 : 0;
        x[i++] = clamp01(aptitude);
        x[i++] = clamp01(affinity);
        x[i++] = familyThere ? 1 : 0;
        x[i++] = clamp01(Math.log1p(Math.max(0, daysInTrade)) / Math.log(61));
        x[i++] = novelty();
        x[i++] = clamp01(recentMean);
        x[i++] = clamp01(levelsGained / 5.0);
        x[i++] = clamp01(thanksThere / 5.0);
        x[i++] = clamp01(idleShare);
        x[i++] = Math.max(-1, Math.min(1, moodDelta));
        x[i++] = clamp01(goodwill);
        x[i] = clamp01(retention);
        return x;
    }

    /** The same situation with today's mood taken out: how the citizen rates the trade itself. */
    public WorkDay neutralMood()
    {
        return new WorkDay(calling, apprentice, aptitude, affinity, familyThere, daysInTrade, recentMean, levelsGained, thanksThere, idleShare, 0,
            goodwill, retention);
    }

    public static double clamp01(final double v)
    {
        return Math.max(0, Math.min(1, v));
    }
}
