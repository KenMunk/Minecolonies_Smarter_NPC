package com.kenmunk.smarternpc.brain;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.SplittableRandom;
import java.util.UUID;

/**
 * A citizen's own preference network (Feature 2): predicts how much this one citizen would enjoy a trade in a given
 * situation. Nothing is shared between citizens.
 * <p>
 * <b>Starting weights</b> are fitted to the citizen's own prior: the {@link Satisfaction} formula with its personal
 * coefficients (from personality and baseline mood) and a <i>hunch</i> of its enjoyments instead of the true ones.
 * The fit is seeded from the UUID, so the starting weights ({@link #anchorFor}) can be re-derived instead of saved.
 * <b>Experience</b> trains it, with L2 pulling toward the starting weights.
 */
public final class PreferenceNet
{
    private static final int[] LAYERS = {WorkDay.SIZE, 8, 1};
    private static final int REPLAY = 16;
    private static final int FIT_STEPS = 250;
    private static final int FIT_BATCH = 16;
    private static final double HUNCH_SIGMA = 0.30;
    private static final double SELF_SIGMA = 0.05;
    private static final TrainingConfig FIT = new TrainingConfig(0.02, 0.9, 0.999, 0, 1.0, 0, 2.0);
    private static final double LEARNING_RATE = 0.01;
    private static final double ANCHOR_L2 = 0.003;
    private static final int VERSION = 1;

    private final Mlp net;
    private final Mlp anchor;
    private final Deque<double[]> replay = new ArrayDeque<>();
    private int days;

    private PreferenceNet(final Mlp net, final Mlp anchor)
    {
        this.net = net;
        this.anchor = anchor;
    }

    private static long seed(final UUID uuid)
    {
        return uuid.getMostSignificantBits() ^ Long.rotateLeft(uuid.getLeastSignificantBits(), 17) ^ 0x2545F4914F6CDD1DL;
    }

    /** The starting weights: the citizen's prior about itself, distilled into the network. Deterministic per citizen. */
    public static Mlp anchorFor(final UUID uuid, final Makeup makeup, final Personality p)
    {
        final long seed = seed(uuid);
        final SplittableRandom r = new SplittableRandom(seed);
        final Makeup hunch = makeup.hunch(seed * 31 + 7, HUNCH_SIGMA);
        final Satisfaction.Coefficients self = Satisfaction.Coefficients.of(p).blurred(r, SELF_SIGMA);
        final Mlp m = new Mlp(seed, LAYERS);
        for (int step = 0; step < FIT_STEPS; step++)
        {
            final Mlp.Gradients g = m.newGradients();
            for (int b = 0; b < FIT_BATCH; b++)
            {
                final WorkDay d = randomDay(r);
                final Mlp.Activations act = m.forward(d.encode());
                final double err = act.output()[0] - Satisfaction.expected(hunch, self, d);
                m.accumulateGradients(act, new double[] {2 * err}, g);
            }
            m.applyAdam(g, FIT);
        }
        return m.copy();
    }

    static WorkDay randomDay(final SplittableRandom r)
    {
        final Calling c = Calling.values()[r.nextInt(Calling.COUNT)];
        final double days = r.nextDouble() < 0.3 ? 0 : -Math.log(Math.max(1e-6, r.nextDouble())) * 8;
        return new WorkDay(c, r.nextBoolean(), r.nextDouble(), 0.2 + 0.7 * r.nextDouble(), r.nextDouble() < 0.2, days,
            days == 0 ? 0.5 : r.nextDouble(), days == 0 ? 0 : r.nextDouble() * 4, r.nextDouble() * 3, r.nextDouble() * 0.5,
            (r.nextDouble() - 0.5) * 0.6, r.nextDouble() * 0.6, r.nextDouble() < 0.1 ? r.nextDouble() : 0);
    }

    public static PreferenceNet create(final UUID uuid, final Makeup makeup, final Personality p)
    {
        final Mlp a = anchorFor(uuid, makeup, p);
        return new PreferenceNet(a.copy(), a);
    }

    /** How much the citizen expects to enjoy {@code d}, in [0, 1]. */
    public double predict(final WorkDay d)
    {
        return WorkDay.clamp01(net.predict(d.encode())[0]);
    }

    /**
     * Learns from one real day.
     *
     * @param felt      the satisfaction actually felt
     * @param rateScale learning-rate multiplier (adaptable citizens revise their views faster)
     * @return the error before learning
     */
    public double learn(final WorkDay d, final double felt, final double rateScale)
    {
        final double[] x = d.encode();
        final double[] sample = new double[x.length + 1];
        System.arraycopy(x, 0, sample, 0, x.length);
        sample[x.length] = felt;
        final double before = net.predict(x)[0] - felt;
        final TrainingConfig cfg = new TrainingConfig(LEARNING_RATE * Math.max(0.25, rateScale), 0.9, 0.999, ANCHOR_L2, 1.0, 0, 2.0);
        replay.addLast(sample);
        while (replay.size() > REPLAY)
        {
            replay.removeFirst();
        }
        for (int step = 0; step < 4; step++)
        {
            final Mlp.Gradients g = net.newGradients();
            for (final double[] s : replay)
            {
                final double[] in = new double[s.length - 1];
                System.arraycopy(s, 0, in, 0, in.length);
                final Mlp.Activations act = net.forward(in);
                final double weight = s == sample ? 2.0 : 1.0; // today counts double
                net.accumulateGradients(act, new double[] {weight * 2 * (act.output()[0] - s[s.length - 1])}, g);
            }
            net.applyAdam(g, cfg, anchor);
        }
        days++;
        return before;
    }

    /** Days it has learned from. */
    public int days()
    {
        return days;
    }

    /** Back to its starting weights. */
    public PreferenceNet reset()
    {
        return new PreferenceNet(anchor.copy(), anchor);
    }

    // ---- persistence (the anchor is re-derived, not saved) ----

    public byte[] toBytes()
    {
        try
        {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes))
            {
                out.writeInt(VERSION);
                out.writeInt(days);
                net.write(out);
                out.writeInt(replay.size());
                for (final double[] s : replay)
                {
                    out.writeInt(s.length);
                    for (final double v : s)
                    {
                        out.writeFloat((float) v);
                    }
                }
            }
            return bytes.toByteArray();
        }
        catch (final IOException e)
        {
            throw new IllegalStateException("Could not serialize a preference network", e);
        }
    }

    /** @return the saved network, or a fresh one from {@code anchor} if the blob is missing or unreadable */
    public static PreferenceNet fromBytes(final byte[] blob, final Mlp anchor)
    {
        if (blob == null || blob.length == 0)
        {
            return new PreferenceNet(anchor.copy(), anchor);
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob)))
        {
            if (in.readInt() != VERSION)
            {
                return new PreferenceNet(anchor.copy(), anchor);
            }
            final int days = in.readInt();
            final Mlp net = Mlp.read(in);
            if (net.inputSize() != WorkDay.SIZE)
            {
                return new PreferenceNet(anchor.copy(), anchor);
            }
            final PreferenceNet p = new PreferenceNet(net, anchor);
            p.days = days;
            final int n = in.readInt();
            for (int i = 0; i < n; i++)
            {
                final double[] s = new double[in.readInt()];
                for (int j = 0; j < s.length; j++)
                {
                    s[j] = in.readFloat();
                }
                p.replay.addLast(s);
            }
            return p;
        }
        catch (final IOException | RuntimeException e)
        {
            return new PreferenceNet(anchor.copy(), anchor);
        }
    }
}
