package com.kenmunk.smarternpc.brain;

import java.util.SplittableRandom;

/**
 * How a working day feels (Feature 2). The innate enjoyment of the calling is the hidden part; the rest is weighted by
 * the citizen's own personality, which is why every citizen needs its own {@link PreferenceNet} to learn it.
 */
public final class Satisfaction
{
    /** Daily noise: no two days at the same trade feel quite the same. */
    public static final double NOISE = 0.12;

    /**
     * The personal weights of the formula.
     *
     * @param skill   how much being good at the work matters
     * @param social  how much the people there matter
     * @param novelty how much new (positive) or familiar (negative) work appeals
     * @param idle    how much standing idle hurts
     */
    public record Coefficients(double skill, double social, double novelty, double idle)
    {
        public static Coefficients of(final Personality p)
        {
            return new Coefficients(0.05 + 0.20 * p.diligence(), 0.05 + 0.25 * p.helpfulness(), 0.20 * p.curiosity() - 0.10 * p.conservatism(),
                0.10 + 0.20 * p.diligence());
        }

        /** The citizen's rough idea of its own weights. */
        public Coefficients blurred(final SplittableRandom r, final double sigma)
        {
            return new Coefficients(skill + sigma * Makeup.gaussian(r), social + sigma * Makeup.gaussian(r), novelty + sigma * Makeup.gaussian(r),
                idle + sigma * Makeup.gaussian(r));
        }
    }

    private Satisfaction()
    {
    }

    /** The noise-free satisfaction of {@code d} for someone with these enjoyments, mood and weights. */
    public static double expected(final Makeup m, final Coefficients k, final WorkDay d)
    {
        final double s = m.enjoyment(d.calling())
            + k.skill() * (d.aptitude() - 0.5)
            + k.social() * (d.affinity() - 0.5) + (d.familyThere() ? 0.05 : 0.0)
            + k.novelty() * (d.novelty() - 0.5)
            - k.idle() * d.idleShare()
            + 0.10 * d.goodwill()
            + 0.20 * (m.baselineMood() - 0.5)
            + 0.10 * d.moodDelta()
            + 0.15 * d.retention()
            - (d.apprentice() ? 0.05 : 0.0);
        return WorkDay.clamp01(s);
    }

    /** One real day: the expected satisfaction plus daily noise. */
    public static double felt(final Makeup m, final Personality p, final WorkDay d, final SplittableRandom r)
    {
        return WorkDay.clamp01(expected(m, Coefficients.of(p), d) + NOISE * Makeup.gaussian(r));
    }
}
