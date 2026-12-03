package com.kenmunk.smarternpc.brain;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;

/**
 * A small fully connected network: tanh hidden layers and a linear output layer, trained with Adam.
 * <p>
 * Pure Java with no Minecraft types, so it can be unit tested and run anywhere. The networks used here
 * hold a few thousand weights, so one forward and backward pass costs microseconds.
 * <p>
 * The output layer starts at zero, so a new network outputs exactly 0. This is deliberate:
 * {@link CandidateScorer} adds this output on top of a hand-written heuristic, so an untrained brain
 * behaves exactly like the heuristic.
 */
public final class Mlp
{
    private static final int FORMAT_VERSION = 1;

    private final int[] sizes;
    /** weights[l] is a row-major (sizes[l+1] x sizes[l]) matrix. */
    private final double[][] weights;
    private final double[][] biases;

    // Adam optimizer state
    private final double[][] mW, vW, mB, vB;
    private long adamStep;

    public Mlp(final long seed, final int... sizes)
    {
        if (sizes.length < 2)
        {
            throw new IllegalArgumentException("Need at least input and output layer sizes");
        }
        this.sizes = sizes.clone();
        final int layers = sizes.length - 1;
        weights = new double[layers][];
        biases = new double[layers][];
        mW = new double[layers][];
        vW = new double[layers][];
        mB = new double[layers][];
        vB = new double[layers][];

        final Random rng = new Random(seed);
        for (int l = 0; l < layers; l++)
        {
            final int in = sizes[l];
            final int out = sizes[l + 1];
            weights[l] = new double[in * out];
            biases[l] = new double[out];
            mW[l] = new double[in * out];
            vW[l] = new double[in * out];
            mB[l] = new double[out];
            vB[l] = new double[out];
            if (l < layers - 1)
            {
                // Xavier/Glorot uniform init for tanh layers
                final double limit = Math.sqrt(6.0 / (in + out));
                for (int i = 0; i < weights[l].length; i++)
                {
                    weights[l][i] = (rng.nextDouble() * 2 - 1) * limit;
                }
            }
            // The output layer stays at zero: the network starts as a no-op on top of the heuristic.
        }
    }

    public int inputSize()
    {
        return sizes[0];
    }

    public int outputSize()
    {
        return sizes[sizes.length - 1];
    }

    public int[] layerSizes()
    {
        return sizes.clone();
    }

    public int parameterCount()
    {
        int n = 0;
        for (int l = 0; l < weights.length; l++)
        {
            n += weights[l].length + biases[l].length;
        }
        return n;
    }

    /** Forward pass without keeping activations. */
    public double[] predict(final double[] input)
    {
        return forward(input).output();
    }

    /** Forward pass that keeps the activations needed for {@link #accumulateGradients}. */
    public Activations forward(final double[] input)
    {
        if (input.length != sizes[0])
        {
            throw new IllegalArgumentException("Expected " + sizes[0] + " inputs, got " + input.length);
        }
        final double[][] acts = new double[sizes.length][];
        acts[0] = input;
        for (int l = 0; l < weights.length; l++)
        {
            final int in = sizes[l];
            final int out = sizes[l + 1];
            final double[] prev = acts[l];
            final double[] next = new double[out];
            final boolean hidden = l < weights.length - 1;
            for (int o = 0; o < out; o++)
            {
                double sum = biases[l][o];
                final int row = o * in;
                for (int i = 0; i < in; i++)
                {
                    sum += weights[l][row + i] * prev[i];
                }
                next[o] = hidden ? Math.tanh(sum) : sum;
            }
            acts[l + 1] = next;
        }
        return new Activations(acts);
    }

    public Gradients newGradients()
    {
        final double[][] gw = new double[weights.length][];
        final double[][] gb = new double[biases.length][];
        for (int l = 0; l < weights.length; l++)
        {
            gw[l] = new double[weights[l].length];
            gb[l] = new double[biases[l].length];
        }
        return new Gradients(gw, gb);
    }

    /**
     * Backpropagates dLoss/dOutput through one forward pass and adds the result to {@code grads}.
     * Call it once per sample in a batch, then {@link #applyAdam} once.
     */
    public void accumulateGradients(final Activations activations, final double[] dOutput, final Gradients grads)
    {
        final double[][] acts = activations.layers();
        double[] delta = dOutput.clone();
        for (int l = weights.length - 1; l >= 0; l--)
        {
            final int in = sizes[l];
            final int out = sizes[l + 1];
            final double[] prev = acts[l];
            for (int o = 0; o < out; o++)
            {
                grads.biases[l][o] += delta[o];
                final int row = o * in;
                for (int i = 0; i < in; i++)
                {
                    grads.weights[l][row + i] += delta[o] * prev[i];
                }
            }
            if (l > 0)
            {
                final double[] prevDelta = new double[in];
                for (int i = 0; i < in; i++)
                {
                    double sum = 0;
                    for (int o = 0; o < out; o++)
                    {
                        sum += weights[l][o * in + i] * delta[o];
                    }
                    // the previous layer is a tanh layer: d tanh = 1 - a^2
                    prevDelta[i] = sum * (1 - prev[i] * prev[i]);
                }
                delta = prevDelta;
            }
        }
        grads.count++;
    }

    /** One Adam step using the averaged gradients, with L2 decay and global-norm clipping. */
    public void applyAdam(final Gradients grads, final TrainingConfig cfg)
    {
        applyAdam(grads, cfg, null);
    }

    /**
     * One Adam step whose L2 decay pulls the weights toward {@code anchor}'s instead of toward zero. Used by the personal
     * preference networks, so a citizen changes with experience without drifting away from who it started as.
     *
     * @param anchor a network of the same shape, or null for plain decay toward zero
     */
    public void applyAdam(final Gradients grads, final TrainingConfig cfg, final Mlp anchor)
    {
        if (anchor != null && !Arrays.equals(anchor.sizes, sizes))
        {
            throw new IllegalArgumentException("Anchor network has a different shape");
        }
        if (grads.count == 0)
        {
            return;
        }
        final double scale = 1.0 / grads.count;
        double normSq = 0;
        for (int l = 0; l < weights.length; l++)
        {
            for (final double g : grads.weights[l])
            {
                normSq += (g * scale) * (g * scale);
            }
            for (final double g : grads.biases[l])
            {
                normSq += (g * scale) * (g * scale);
            }
        }
        final double norm = Math.sqrt(normSq);
        final double clip = norm > cfg.gradientClipNorm() ? cfg.gradientClipNorm() / norm : 1.0;

        adamStep++;
        final double b1 = cfg.beta1();
        final double b2 = cfg.beta2();
        final double corr1 = 1 - Math.pow(b1, adamStep);
        final double corr2 = 1 - Math.pow(b2, adamStep);
        final double lr = cfg.learningRate();

        for (int l = 0; l < weights.length; l++)
        {
            for (int i = 0; i < weights[l].length; i++)
            {
                final double pull = anchor == null ? weights[l][i] : weights[l][i] - anchor.weights[l][i];
                final double g = grads.weights[l][i] * scale * clip + cfg.l2() * pull;
                mW[l][i] = b1 * mW[l][i] + (1 - b1) * g;
                vW[l][i] = b2 * vW[l][i] + (1 - b2) * g * g;
                weights[l][i] -= lr * (mW[l][i] / corr1) / (Math.sqrt(vW[l][i] / corr2) + 1e-8);
            }
            for (int i = 0; i < biases[l].length; i++)
            {
                final double g = grads.biases[l][i] * scale * clip;
                mB[l][i] = b1 * mB[l][i] + (1 - b1) * g;
                vB[l][i] = b2 * vB[l][i] + (1 - b2) * g * g;
                biases[l][i] -= lr * (mB[l][i] / corr1) / (Math.sqrt(vB[l][i] / corr2) + 1e-8);
            }
        }
    }

    /** A deep copy of the weights and biases, with fresh optimizer state. */
    public Mlp copy()
    {
        final Mlp m = new Mlp(0L, sizes);
        for (int l = 0; l < weights.length; l++)
        {
            System.arraycopy(weights[l], 0, m.weights[l], 0, weights[l].length);
            System.arraycopy(biases[l], 0, m.biases[l], 0, biases[l].length);
        }
        return m;
    }

    /** Resets to a freshly initialized network: the "brain reset" command. */
    public Mlp freshCopy(final long seed)
    {
        return new Mlp(seed, sizes);
    }

    // ---- persistence (DataOutput keeps this Minecraft-free; the mod wraps it in a world SavedData) ----

    public void write(final DataOutput out) throws IOException
    {
        out.writeInt(FORMAT_VERSION);
        out.writeInt(sizes.length);
        for (final int s : sizes)
        {
            out.writeInt(s);
        }
        out.writeLong(adamStep);
        for (int l = 0; l < weights.length; l++)
        {
            writeArray(out, weights[l]);
            writeArray(out, biases[l]);
            writeArray(out, mW[l]);
            writeArray(out, vW[l]);
            writeArray(out, mB[l]);
            writeArray(out, vB[l]);
        }
    }

    public static Mlp read(final DataInput in) throws IOException
    {
        final int version = in.readInt();
        if (version != FORMAT_VERSION)
        {
            throw new IOException("Unsupported brain format version " + version);
        }
        final int[] sizes = new int[in.readInt()];
        for (int i = 0; i < sizes.length; i++)
        {
            sizes[i] = in.readInt();
        }
        final Mlp mlp = new Mlp(0L, sizes);
        mlp.adamStep = in.readLong();
        for (int l = 0; l < mlp.weights.length; l++)
        {
            readArray(in, mlp.weights[l]);
            readArray(in, mlp.biases[l]);
            readArray(in, mlp.mW[l]);
            readArray(in, mlp.vW[l]);
            readArray(in, mlp.mB[l]);
            readArray(in, mlp.vB[l]);
        }
        return mlp;
    }

    private static void writeArray(final DataOutput out, final double[] a) throws IOException
    {
        for (final double v : a)
        {
            out.writeDouble(v);
        }
    }

    private static void readArray(final DataInput in, final double[] a) throws IOException
    {
        for (int i = 0; i < a.length; i++)
        {
            a[i] = in.readDouble();
        }
    }

    /** Package-private, for gradient checks in tests. */
    double[][] rawWeights()
    {
        return weights;
    }

    @Override
    public String toString()
    {
        return "Mlp" + Arrays.toString(sizes) + " params=" + parameterCount() + " steps=" + adamStep;
    }

    public record Activations(double[][] layers)
    {
        public double[] output()
        {
            return layers[layers.length - 1];
        }
    }

    public static final class Gradients
    {
        final double[][] weights;
        final double[][] biases;
        int count;

        Gradients(final double[][] weights, final double[][] biases)
        {
            this.weights = weights;
            this.biases = biases;
        }
    }
}
