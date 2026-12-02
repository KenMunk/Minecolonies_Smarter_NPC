package com.kenmunk.smarternpc.brain;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * One training example: the chosen option's features and heuristic, the total reward it earned, and
 * how much this example counts.
 */
public record Sample(double[] features, double heuristic, double target, double weight)
{
    public void write(final DataOutput out) throws IOException
    {
        out.writeInt(features.length);
        for (final double f : features)
        {
            out.writeDouble(f);
        }
        out.writeDouble(heuristic);
        out.writeDouble(target);
        out.writeDouble(weight);
    }

    public static Sample read(final DataInput in) throws IOException
    {
        final double[] features = new double[in.readInt()];
        for (int i = 0; i < features.length; i++)
        {
            features[i] = in.readDouble();
        }
        return new Sample(features, in.readDouble(), in.readDouble(), in.readDouble());
    }
}
