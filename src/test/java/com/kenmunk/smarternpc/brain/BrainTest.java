package com.kenmunk.smarternpc.brain;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class BrainTest
{
    private static final int IN = 6;

    @Test
    void freshNetworkIsANoOpOnTopOfTheHeuristic()
    {
        final CandidateScorer scorer = new CandidateScorer(new Mlp(1, IN, 16, 8, 1));
        final Candidate<String> c = new Candidate<>(new double[] {0.3, -1, 2, 0, 0.5, 1}, 0.42, "x");
        assertEquals(0.42, scorer.score(c), 1e-12);
    }

    @Test
    void backpropMatchesNumericalGradient()
    {
        final Mlp net = new Mlp(7, IN, 5, 4, 1);
        // the zero-initialized output layer would make hidden gradients 0, so randomize it for the check
        final Random r = new Random(3);
        final double[][] w = net.rawWeights();
        for (int i = 0; i < w[2].length; i++)
        {
            w[2][i] = r.nextGaussian() * 0.5;
        }
        final double[] x = {0.1, -0.4, 0.9, 0.3, -0.2, 0.7};

        final Mlp.Gradients g = net.newGradients();
        net.accumulateGradients(net.forward(x), new double[] {1.0}, g); // d(out)/d(params)

        final double eps = 1e-6;
        for (int l = 0; l < w.length; l++)
        {
            for (int i = 0; i < w[l].length; i += 3)
            {
                final double orig = w[l][i];
                w[l][i] = orig + eps;
                final double plus = net.predict(x)[0];
                w[l][i] = orig - eps;
                final double minus = net.predict(x)[0];
                w[l][i] = orig;
                assertEquals((plus - minus) / (2 * eps), g.weights[l][i], 1e-6, "layer " + l + " weight " + i);
            }
        }
    }

    @Test
    void greedySelectionPicksBestAndHighTemperatureExplores()
    {
        final CandidateScorer scorer = new CandidateScorer(new Mlp(1, IN, 8, 1));
        final List<Candidate<String>> cs = List.of(
            new Candidate<>(new double[IN], 0.1, "a"),
            new Candidate<>(new double[IN], 0.9, "b"),
            new Candidate<>(new double[IN], 0.5, "c"));
        final Random rng = new Random(0);
        assertEquals("b", scorer.select(cs, 0, rng).chosen().payload());

        final var hot = scorer.select(cs, 100, rng);
        for (final double p : hot.probabilities())
        {
            assertEquals(1.0 / 3, p, 0.01);
        }
    }

    @Test
    void ledgerCombinesFeedbackClipsAndWeightsByStrongestSource()
    {
        final DecisionLedger ledger = new DecisionLedger(3.0);
        final Candidate<String> c = new Candidate<>(new double[IN], 0.2, "x");
        final long id = ledger.open(c, 0.7, 100, 1000);

        assertTrue(ledger.addFeedback(id, FeedbackSource.CRAFT_OUTCOME, 1.0));
        assertTrue(ledger.addFeedback(id, FeedbackSource.NPC, 0.3));
        assertTrue(ledger.addFeedback(id, FeedbackSource.PLAYER, 2.0));
        final Sample s = ledger.close(id).orElseThrow();
        assertEquals(3.0, s.target(), 1e-12, "1.0 + 0.3 + 2.0 clipped to 3");
        assertEquals(FeedbackSource.PLAYER.sampleWeight(), s.weight(), 1e-12);
        assertFalse(ledger.addFeedback(id, FeedbackSource.NPC, 1), "closed decisions reject feedback");
    }

    @Test
    void ledgerExpiryDropsDecisionsWithoutFeedback()
    {
        final DecisionLedger ledger = new DecisionLedger(3.0);
        final Candidate<String> c = new Candidate<>(new double[IN], 0, "x");
        final long silent = ledger.open(c, 1, 0, 50);
        final long rated = ledger.open(c, 1, 0, 50);
        ledger.addFeedback(rated, FeedbackSource.CRAFT_OUTCOME, -0.5);

        assertTrue(ledger.expire(49).isEmpty());
        final List<Sample> out = ledger.expire(50);
        assertEquals(1, out.size());
        assertEquals(-0.5, out.get(0).target(), 1e-12);
        assertFalse(ledger.isOpen(silent));
    }

    /**
     * End to end: the heuristic prefers option A, but feedback rewards B whenever feature 0 is high.
     * After a few hundred decisions with delayed feedback, greedy choices should follow that rule.
     */
    @Test
    void feedbackTeachesTheScorerToOverrideAMisleadingHeuristic()
    {
        final Random rng = new Random(42);
        final TrainingConfig cfg = TrainingConfig.defaults();
        final CandidateScorer scorer = new CandidateScorer(new Mlp(11, IN, 16, 8, 1));
        final OnlineTrainer trainer = new OnlineTrainer(scorer, new ReplayBuffer(512), cfg, rng);
        final DecisionLedger ledger = new DecisionLedger(cfg.rewardClip());

        for (int t = 0; t < 600; t++)
        {
            final double ctx = rng.nextDouble();               // e.g. "how scarce are the ingredients"
            final List<Candidate<String>> cs = options(ctx);
            final var sel = scorer.select(cs, 0.3, rng);       // a fairly curious citizen
            final long id = ledger.open(sel.chosen(), sel.chosenProbability(), t, 10);

            final boolean bIsRight = ctx > 0.5;
            final boolean choseB = sel.chosen().payload().equals("B");
            ledger.addFeedback(id, FeedbackSource.CRAFT_OUTCOME, choseB == bIsRight ? 1.0 : -0.5);
            if (rng.nextDouble() < 0.1)                         // the player clicks now and then
            {
                ledger.addFeedback(id, FeedbackSource.PLAYER, choseB == bIsRight ? 1.5 : -1.5);
            }
            ledger.close(id).ifPresent(trainer::learn);
        }

        int correct = 0;
        for (int i = 0; i < 200; i++)
        {
            final double ctx = i / 200.0;
            final String pick = scorer.select(options(ctx), 0, rng).chosen().payload();
            if (pick.equals(ctx > 0.5 ? "B" : "A"))
            {
                correct++;
            }
        }
        assertTrue(correct >= 180, "expected the learned policy to be >=90% right, was " + correct + "/200");
    }

    private static List<Candidate<String>> options(final double ctx)
    {
        // feature layout: [ctx, isA, isB, bias-ish, 0, 0]
        return List.of(
            new Candidate<>(new double[] {ctx, 1, 0, 1, 0, 0}, 0.4, "A"),
            new Candidate<>(new double[] {ctx, 0, 1, 1, 0, 0}, 0.1, "B"));
    }

    @Test
    void brainStateSurvivesSaveAndLoad() throws IOException
    {
        final Random rng = new Random(5);
        final TrainingConfig cfg = TrainingConfig.defaults();
        final CandidateScorer scorer = new CandidateScorer(new Mlp(2, IN, 8, 1));
        final ReplayBuffer replay = new ReplayBuffer(4);
        final OnlineTrainer trainer = new OnlineTrainer(scorer, replay, cfg, rng);
        for (int i = 0; i < 6; i++) // wraps the ring buffer
        {
            trainer.learn(new Sample(new double[] {i, 1, 0, 0, 0, 1}, 0, i % 2 == 0 ? 1 : -1, 1));
        }
        final DecisionLedger ledger = new DecisionLedger(3);
        final long id = ledger.open(new Candidate<>(new double[IN], 0.3, "x"), 0.5, 10, 100);
        ledger.addFeedback(id, FeedbackSource.NPC, 0.25);

        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes))
        {
            scorer.net().write(out);
            replay.write(out);
            ledger.write(out);
        }
        final DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        final Mlp net2 = Mlp.read(in);
        final ReplayBuffer replay2 = ReplayBuffer.read(in);
        final DecisionLedger ledger2 = DecisionLedger.read(in, 3);

        final double[] probe = {0.5, 1, 0, 0, 0, 1};
        assertEquals(scorer.net().predict(probe)[0], net2.predict(probe)[0], 0.0);
        assertEquals(4, replay2.size());
        assertEquals(0.25, ledger2.close(id).orElseThrow().target(), 1e-12);
        assertEquals(id + 1, ledger2.open(new Candidate<>(new double[IN], 0, "y"), 1, 0, 1), "ids continue after load");
    }
}
