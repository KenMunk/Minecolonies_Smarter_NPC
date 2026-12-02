package com.kenmunk.smarternpc.brain;

import java.util.SplittableRandom;
import java.util.UUID;

/**
 * Fixed personality traits in [0, 1], derived from the citizen's UUID so they never change and need no saving.
 *
 * @param curiosity    explores options and makes trips to study the board
 * @param diligence    willing to take on extra work
 * @param helpfulness  helps other buildings' needs; speaks more politely
 * @param conservatism prefers the safe choice (DEFER) and exploits more than it explores
 */
public record Personality(double curiosity, double diligence, double helpfulness, double conservatism)
{
    public static Personality of(final UUID uuid)
    {
        final SplittableRandom rng = new SplittableRandom(uuid.getMostSignificantBits() ^ (uuid.getLeastSignificantBits() * 31));
        return new Personality(trait(rng), trait(rng), trait(rng), trait(rng));
    }

    /** Average of two uniforms: centered, with fewer extremes than a single uniform. */
    private static double trait(final SplittableRandom rng)
    {
        return (rng.nextDouble() + rng.nextDouble()) / 2.0;
    }

    /** Softmax temperature: curious citizens explore, conservative ones exploit. */
    public double temperature()
    {
        return Math.max(0.02, 0.05 + 0.30 * curiosity - 0.10 * conservatism);
    }

    /** Speech style index used to pick message wording: 0 blunt, 1 plain, 2 polite. */
    public int speechStyle()
    {
        return helpfulness < 0.4 ? 0 : helpfulness < 0.65 ? 1 : 2;
    }

    public String describe()
    {
        return String.format("curiosity %.2f, diligence %.2f, helpfulness %.2f, conservatism %.2f",
            curiosity, diligence, helpfulness, conservatism);
    }
}
