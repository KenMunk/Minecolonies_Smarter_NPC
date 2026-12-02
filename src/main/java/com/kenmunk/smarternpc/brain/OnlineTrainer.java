package com.kenmunk.smarternpc.brain;

import java.util.List;
import java.util.Random;

/**
 * Trains the scorer network one closed decision at a time.
 * <p>
 * Training target: the network learns {@code reward - heuristic}, so {@code heuristic + net(x)} predicts
 * the reward. Each update uses the new sample plus a mini-batch replayed from past samples, all weighted
 * by {@link Sample#weight()} so player feedback outweighs automatic signals.
 */
public final class OnlineTrainer
{
    private final CandidateScorer scorer;
    private final ReplayBuffer replay;
    private final TrainingConfig cfg;
    private final Random rng;
    private long updates;

    public OnlineTrainer(final CandidateScorer scorer, final ReplayBuffer replay, final TrainingConfig cfg, final Random rng)
    {
        this.scorer = scorer;
        this.replay = replay;
        this.cfg = cfg;
        this.rng = rng;
    }

    /** One Adam step on {@code fresh} plus a replayed mini-batch; afterwards {@code fresh} joins the buffer. */
    public double learn(final Sample fresh)
    {
        final Mlp net = scorer.net();
        final Mlp.Gradients grads = net.newGradients();
        double loss = accumulate(net, fresh, grads);
        final List<Sample> batch = replay.sample(cfg.replayBatch(), rng);
        for (final Sample s : batch)
        {
            loss += accumulate(net, s, grads);
        }
        net.applyAdam(grads, cfg);
        replay.add(fresh);
        updates++;
        return loss / (1 + batch.size());
    }

    /** Replay-only step, for spare tick budget. Does nothing if the buffer is empty. */
    public void rehearse()
    {
        final List<Sample> batch = replay.sample(cfg.replayBatch(), rng);
        if (batch.isEmpty())
        {
            return;
        }
        final Mlp net = scorer.net();
        final Mlp.Gradients grads = net.newGradients();
        for (final Sample s : batch)
        {
            accumulate(net, s, grads);
        }
        net.applyAdam(grads, cfg);
        updates++;
    }

    private double accumulate(final Mlp net, final Sample s, final Mlp.Gradients grads)
    {
        final Mlp.Activations act = net.forward(s.features());
        final double target = Math.max(-cfg.rewardClip(), Math.min(cfg.rewardClip(), s.target()));
        final double err = s.heuristic() + act.output()[0] - target;
        net.accumulateGradients(act, new double[] {2 * s.weight() * err}, grads);
        return s.weight() * err * err;
    }

    public long updates()
    {
        return updates;
    }

    public ReplayBuffer replay()
    {
        return replay;
    }
}
