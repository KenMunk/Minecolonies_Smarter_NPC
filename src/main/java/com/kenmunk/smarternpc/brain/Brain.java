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
 * The world's shared decision brain: scorer network, decision ledger, replay buffer and trainer, saved
 * together as one byte blob.
 */
public final class Brain
{
    private static final int BLOB_VERSION = 1;
    private static final int[] LAYERS = {CraftFeatures.SIZE, 24, 12, 1};

    private final TrainingConfig cfg = TrainingConfig.defaults();
    private final Random rng = new Random();
    private final CandidateScorer scorer;
    private final ReplayBuffer replay;
    private final DecisionLedger ledger;
    private final OnlineTrainer trainer;
    private long samplesLearned;
    private double lastLoss;

    private Brain(final Mlp net, final ReplayBuffer replay, final DecisionLedger ledger, final long samplesLearned)
    {
        this.scorer = new CandidateScorer(net);
        this.replay = replay;
        this.ledger = ledger;
        this.trainer = new OnlineTrainer(scorer, replay, cfg, rng);
        this.samplesLearned = samplesLearned;
    }

    public static Brain fresh()
    {
        return new Brain(new Mlp(System.nanoTime(), LAYERS), new ReplayBuffer(2048),
            new DecisionLedger(TrainingConfig.defaults().rewardClip()), 0);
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
        scorer.setNet(new Mlp(System.nanoTime(), LAYERS));
        replay.clear();
        samplesLearned = 0;
        lastLoss = 0;
    }

    public String describe()
    {
        return scorer.net() + ", samples learned " + samplesLearned + ", replay " + replay.size() + "/" + replay.capacity()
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
                out.writeInt(CraftFeatures.VERSION);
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
        if (blob == null || blob.length == 0)
        {
            return fresh();
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob)))
        {
            if (in.readInt() != BLOB_VERSION || in.readInt() != CraftFeatures.VERSION)
            {
                return fresh();
            }
            final long learned = in.readLong();
            final Mlp net = Mlp.read(in);
            final ReplayBuffer replay = ReplayBuffer.read(in);
            final DecisionLedger ledger = DecisionLedger.read(in, TrainingConfig.defaults().rewardClip());
            return new Brain(net, replay, ledger, learned);
        }
        catch (final IOException | RuntimeException e)
        {
            return fresh();
        }
    }
}
