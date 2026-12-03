package com.kenmunk.smarternpc.brain;

import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.UUID;

/**
 * Who a citizen is, beyond {@link Personality}: how much it would enjoy each {@link Calling} (hidden; experience slowly
 * reveals it) and its baseline mood (some people are just sunnier). Founders draw both from their UUID; children
 * inherit half from their parents.
 *
 * @param enjoyments   per calling, in [0, 1]
 * @param baselineMood in [0, 1]
 */
public record Makeup(double[] enjoyments, double baselineMood)
{
    private static final long SALT = 0x5DEECE66DL;

    public Makeup
    {
        if (enjoyments.length != Calling.COUNT)
        {
            throw new IllegalArgumentException("Need " + Calling.COUNT + " enjoyments");
        }
        enjoyments = enjoyments.clone();
    }

    private static SplittableRandom rng(final UUID uuid)
    {
        return new SplittableRandom((uuid.getMostSignificantBits() * 31 + uuid.getLeastSignificantBits()) ^ SALT);
    }

    /** A founder: a low base for every calling plus one strong calling, sometimes a second. */
    public static Makeup founder(final UUID uuid)
    {
        final SplittableRandom r = rng(uuid);
        final double[] e = new double[Calling.COUNT];
        for (int i = 0; i < e.length; i++)
        {
            e[i] = 0.15 + 0.35 * r.nextDouble();
        }
        final int first = r.nextInt(Calling.COUNT);
        e[first] = Math.min(1, e[first] + 0.45);
        if (r.nextBoolean())
        {
            int second = r.nextInt(Calling.COUNT - 1);
            if (second >= first)
            {
                second++;
            }
            e[second] = Math.min(1, e[second] + 0.25);
        }
        final double mood = (r.nextDouble() + r.nextDouble()) / 2;
        return new Makeup(e, mood);
    }

    /** A child: half the mean of its parents, half its own draw. A missing parent's share goes to the child's own draw. */
    public static Makeup inherit(final UUID child, final Makeup a, final Makeup b)
    {
        final Makeup own = founder(child);
        if (a == null && b == null)
        {
            return own;
        }
        final double[] e = new double[Calling.COUNT];
        final double parentWeight = (a != null && b != null) ? 0.5 : 0.25;
        for (int i = 0; i < e.length; i++)
        {
            double fromParents = 0;
            if (a != null)
            {
                fromParents += a.enjoyments[i] * (b != null ? 0.5 : 1.0);
            }
            if (b != null)
            {
                fromParents += b.enjoyments[i] * (a != null ? 0.5 : 1.0);
            }
            e[i] = clamp01(parentWeight * fromParents + (1 - parentWeight) * own.enjoyments[i]);
        }
        double mood = 0;
        mood += a != null ? a.baselineMood * (b != null ? 0.5 : 1.0) : 0;
        mood += b != null ? b.baselineMood * (a != null ? 0.5 : 1.0) : 0;
        return new Makeup(e, clamp01(parentWeight * mood + (1 - parentWeight) * own.baselineMood));
    }

    public double enjoyment(final Calling c)
    {
        return enjoyments[c.ordinal()];
    }

    /** What the citizen believes about itself at first: its enjoyments blurred by noise (deterministic per seed). */
    public Makeup hunch(final long seed, final double sigma)
    {
        final SplittableRandom r = new SplittableRandom(seed);
        final double[] e = new double[Calling.COUNT];
        for (int i = 0; i < e.length; i++)
        {
            e[i] = clamp01(enjoyments[i] + sigma * gaussian(r));
        }
        return new Makeup(e, baselineMood);
    }

    public Calling top()
    {
        int best = 0;
        for (int i = 1; i < enjoyments.length; i++)
        {
            if (enjoyments[i] > enjoyments[best])
            {
                best = i;
            }
        }
        return Calling.values()[best];
    }

    static double gaussian(final SplittableRandom r)
    {
        // Box-Muller
        final double u = Math.max(1e-12, r.nextDouble());
        final double v = r.nextDouble();
        return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * v);
    }

    static double clamp01(final double v)
    {
        return Math.max(0, Math.min(1, v));
    }

    @Override
    public double[] enjoyments()
    {
        return enjoyments.clone();
    }

    @Override
    public boolean equals(final Object o)
    {
        return o instanceof Makeup m && Arrays.equals(enjoyments, m.enjoyments) && baselineMood == m.baselineMood;
    }

    @Override
    public int hashCode()
    {
        return 31 * Arrays.hashCode(enjoyments) + Double.hashCode(baselineMood);
    }
}
