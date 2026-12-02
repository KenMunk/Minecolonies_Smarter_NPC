package com.kenmunk.smarternpc.brain;

import java.util.List;
import java.util.Random;

/**
 * Scores options as {@code heuristic + net(features)} (expected reward) and picks one with a softmax.
 * <p>
 * The softmax temperature comes from personality: a curious citizen explores alternatives, a
 * conservative one nearly always takes the best-scored option. The selection probability is
 * returned so the ledger can record how exploratory each decision was.
 */
public final class CandidateScorer
{
    private Mlp net;

    public CandidateScorer(final Mlp net)
    {
        if (net.outputSize() != 1)
        {
            throw new IllegalArgumentException("Scorer network must have a single output");
        }
        this.net = net;
    }

    public Mlp net()
    {
        return net;
    }

    /** Replaces the network, for the reset command or loading from disk. */
    public void setNet(final Mlp net)
    {
        this.net = net;
    }

    public double score(final Candidate<?> candidate)
    {
        return candidate.heuristic() + net.predict(candidate.features())[0];
    }

    /**
     * @param temperature softmax temperature; values at or below 1e-6 mean greedy (argmax)
     */
    public <T> Selection<T> select(final List<Candidate<T>> candidates, final double temperature, final Random rng)
    {
        if (candidates.isEmpty())
        {
            throw new IllegalArgumentException("No candidates to choose from");
        }
        final int n = candidates.size();
        final double[] scores = new double[n];
        int best = 0;
        for (int i = 0; i < n; i++)
        {
            scores[i] = score(candidates.get(i));
            if (scores[i] > scores[best])
            {
                best = i;
            }
        }

        final double[] probs = new double[n];
        if (temperature <= 1e-6)
        {
            probs[best] = 1.0;
            return new Selection<>(best, candidates.get(best), scores, probs);
        }

        double sum = 0;
        for (int i = 0; i < n; i++)
        {
            probs[i] = Math.exp((scores[i] - scores[best]) / temperature);
            sum += probs[i];
        }
        for (int i = 0; i < n; i++)
        {
            probs[i] /= sum;
        }

        double r = rng.nextDouble();
        int chosen = n - 1;
        for (int i = 0; i < n; i++)
        {
            r -= probs[i];
            if (r <= 0)
            {
                chosen = i;
                break;
            }
        }
        return new Selection<>(chosen, candidates.get(chosen), scores, probs);
    }

    public record Selection<T>(int index, Candidate<T> chosen, double[] scores, double[] probabilities)
    {
        public double chosenProbability()
        {
            return probabilities[index];
        }
    }
}
