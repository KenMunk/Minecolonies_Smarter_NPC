package com.kenmunk.smarternpc.brain;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Fixed-size ring buffer of past samples, replayed during training so the brain doesn't forget. */
public final class ReplayBuffer
{
    private final Sample[] items;
    private int size;
    private int head;

    public ReplayBuffer(final int capacity)
    {
        if (capacity <= 0)
        {
            throw new IllegalArgumentException("capacity must be positive");
        }
        items = new Sample[capacity];
    }

    public void add(final Sample s)
    {
        items[head] = s;
        head = (head + 1) % items.length;
        size = Math.min(size + 1, items.length);
    }

    public int size()
    {
        return size;
    }

    public int capacity()
    {
        return items.length;
    }

    /** Random sample with replacement. Empty if the buffer is empty. */
    public List<Sample> sample(final int count, final Random rng)
    {
        final List<Sample> out = new ArrayList<>(count);
        if (size == 0)
        {
            return out;
        }
        for (int i = 0; i < count; i++)
        {
            out.add(items[rng.nextInt(size)]);
        }
        return out;
    }

    public void clear()
    {
        java.util.Arrays.fill(items, null);
        size = 0;
        head = 0;
    }

    public void write(final DataOutput out) throws IOException
    {
        out.writeInt(items.length);
        out.writeInt(size);
        // write oldest to newest so re-adding restores the order
        final int start = size < items.length ? 0 : head;
        for (int i = 0; i < size; i++)
        {
            items[(start + i) % items.length].write(out);
        }
    }

    public static ReplayBuffer read(final DataInput in) throws IOException
    {
        final ReplayBuffer buf = new ReplayBuffer(in.readInt());
        final int n = in.readInt();
        for (int i = 0; i < n; i++)
        {
            buf.add(Sample.read(in));
        }
        return buf;
    }
}
