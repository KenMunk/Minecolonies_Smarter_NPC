package com.kenmunk.smarternpc.brain;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * A shared decision brain: scorer network, decision ledger, replay buffer and trainer, saved together as one byte
 * blob. There is one per kind of decision ({@link Spec}): the craft-or-acquire brain and the mass-demand
 * (grievance) brain learn separately.
 */
public final class Brain
{
    private static final int BLOB_VERSION = 1;

    /**
     * What a brain decides about: its feature layout (a saved brain with another version starts fresh) and network shape.
     */
    public record Spec(String name, int featureVersion, int[] layers)
    {
    }

    public static final Spec CRAFT = new Spec("craft-or-acquire", CraftFeatures.VERSION, new int[] {CraftFeatures.SIZE, 24, 12, 1});
    public static final Spec GRIEVANCE = new Spec("mass-demand", GrievanceFeatures.VERSION, new int[] {GrievanceFeatures.SIZE, 16, 8, 1});
    /** Feature 2: what a citizen does about its preferences (apprentice, apply, complain, quit). */
    public static final Spec CAREER = new Spec("career", CareerFeatures.VERSION, new int[] {CareerFeatures.SIZE, 24, 12, 1});
    /** Feature 3: whether a builder hires a crew, and how big. */
    public static final Spec CREW = new Spec("contractor", CrewFeatures.VERSION, new int[] {CrewFeatures.SIZE, 16, 8, 1});
    /** Feature 4: how many jobless adults and travelers a guard calls up during a raid. */
    public static final Spec MUSTER = new Spec("captain", MusterFeatures.VERSION, new int[] {MusterFeatures.SIZE, 16, 8, 1});

    private final Spec spec;

    private final TrainingConfig cfg = TrainingConfig.defaults();
    private final Random rng = new Random();
    private final CandidateScorer scorer;
    private final ReplayBuffer replay;
    private final DecisionLedger ledger;
    private final OnlineTrainer trainer;
    private long samplesLearned;
    private double lastLoss;

    private Brain(final Spec spec, final Mlp net, final ReplayBuffer replay, final DecisionLedger ledger, final long samplesLearned)
    {
        this.spec = spec;
        this.scorer = new CandidateScorer(net);
        this.replay = replay;
        this.ledger = ledger;
        this.trainer = new OnlineTrainer(scorer, replay, cfg, rng);
        this.samplesLearned = samplesLearned;
    }

    public static Brain fresh()
    {
        return fresh(CRAFT);
    }

    public static Brain fresh(final Spec spec)
    {
        return new Brain(spec, new Mlp(System.nanoTime(), spec.layers()), new ReplayBuffer(2048),
            new DecisionLedger(TrainingConfig.defaults().rewardClip()), 0);
    }

    public Spec spec()
    {
        return spec;
    }

    public CandidateScorer scorer()
    {
        return scorer;
    }

    public DecisionLedger ledger()
    {
        return ledger;
    }

    public Random rng()
    {
        return rng;
    }

    public <T> CandidateScorer.Selection<T> select(final List<Candidate<T>> candidates, final double temperature)
    {
        return scorer.select(candidates, temperature, rng);
    }

    /** Closes a decision now and trains on it. @return the training target, if there was any feedback */
    public Optional<Double> closeAndLearn(final long decisionId)
    {
        final Optional<Sample> sample = ledger.close(decisionId);
        sample.ifPresent(this::learn);
        return sample.map(Sample::target);
    }

    /** Closes timed-out decisions and trains on them. @return how many produced a training sample */
    public int expireAndLearn(final long nowTick)
    {
        final List<Sample> samples = ledger.expire(nowTick);
        samples.forEach(this::learn);
        return samples.size();
    }

    private void learn(final Sample s)
    {
        lastLoss = trainer.learn(s);
        samplesLearned++;
    }

    /** A spare-time replay step to consolidate what was learned. */
    public void rehearse()
    {
        trainer.rehearse();
    }

    /** Back to a blank network on top of the heuristic. Open decisions are kept. */
    public void resetNetwork()
    {
        scorer.setNet(new Mlp(System.nanoTime(), spec.layers()));
        replay.clear();
        samplesLearned = 0;
        lastLoss = 0;
    }

    public String describe()
    {
        return spec.name() + " " + scorer.net() + ", samples learned " + samplesLearned + ", replay " + replay.size() + "/" + replay.capacity()
            + ", open decisions " + ledger.openCount() + String.format(", last loss %.4f", lastLoss);
    }

    // ---- persistence ----

    public byte[] toBytes()
    {
        try
        {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes))
            {
                out.writeInt(BLOB_VERSION);
                out.writeInt(spec.featureVersion());
                out.writeLong(samplesLearned);
                scorer.net().write(out);
                replay.write(out);
                ledger.write(out);
            }
            return bytes.toByteArray();
        }
        catch (final IOException e)
        {
            throw new IllegalStateException("Could not serialize brain", e);
        }
    }

    /** @return the saved brain, or a fresh one if the blob is missing, corrupt, or from an older feature layout */
    public static Brain fromBytes(final byte[] blob)
    {
        return fromBytes(blob, CRAFT);
    }

    public static Brain fromBytes(final byte[] blob, final Spec spec)
    {
        if (blob == null || blob.length == 0)
        {
            return fresh(spec);
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob)))
        {
            if (in.readInt() != BLOB_VERSION || in.readInt() != spec.featureVersion())
            {
                return fresh(spec);
            }
            final long learned = in.readLong();
            final Mlp net = Mlp.read(in);
            final ReplayBuffer replay = ReplayBuffer.read(in);
            final DecisionLedger ledger = DecisionLedger.read(in, TrainingConfig.defaults().rewardClip());
            if (net.inputSize() != spec.layers()[0])
            {
                return fresh(spec);
            }
            return new Brain(spec, net, replay, ledger, learned);
        }
        catch (final IOException | RuntimeException e)
        {
            return fresh(spec);
        }
    }
}
