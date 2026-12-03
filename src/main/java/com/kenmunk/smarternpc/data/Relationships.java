package com.kenmunk.smarternpc.data;

import net.minecraft.nbt.CompoundTag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Affinity between two citizens of a colony (Feature 2), in [0, 1] where 0.5 means strangers. Seeded by family, it rises
 * with time spent together and thanks, falls with bad verdicts and lost jobs, and drifts back to its seed without
 * contact. Each citizen keeps at most {@link #MAX_PER_CITIZEN}.
 */
public final class Relationships
{
    public static final int MAX_PER_CITIZEN = 16;
    public static final double STRANGERS = 0.5;
    public static final double FAMILY = 0.7;
    private static final double DAILY_DRIFT = 0.02;

    /** "colony:a:b" (a < b) → {affinity, seed, last contact day} */
    private final Map<String, double[]> pairs = new LinkedHashMap<>();

    private static String key(final int colony, final int a, final int b)
    {
        return colony + ":" + Math.min(a, b) + ":" + Math.max(a, b);
    }

    public double get(final int colony, final int a, final int b)
    {
        if (a == b)
        {
            return 1.0;
        }
        final double[] v = pairs.get(key(colony, a, b));
        return v == null ? STRANGERS : v[0];
    }

    /** Makes sure the pair exists with at least this seed (family links). */
    public void seed(final int colony, final int a, final int b, final double seed, final long day)
    {
        if (a == b)
        {
            return;
        }
        final double[] v = pairs.computeIfAbsent(key(colony, a, b), k -> new double[] {seed, seed, day});
        if (v[1] < seed)
        {
            v[0] = Math.max(v[0], seed);
            v[1] = seed;
        }
    }

    public void add(final int colony, final int a, final int b, final double delta, final long day)
    {
        if (a == b || delta == 0)
        {
            return;
        }
        final double[] v = pairs.computeIfAbsent(key(colony, a, b), k -> new double[] {STRANGERS, STRANGERS, day});
        v[0] = Math.max(0, Math.min(1, v[0] + delta));
        v[2] = day;
    }

    /** Once a day: drift toward the seed without contact, and keep each citizen's strongest relationships. */
    public void dailyUpkeep(final long day)
    {
        final Map<String, List<String>> byCitizen = new HashMap<>();
        for (final Map.Entry<String, double[]> e : pairs.entrySet())
        {
            final double[] v = e.getValue();
            if (day - (long) v[2] > 0)
            {
                v[0] += (v[1] - v[0]) * DAILY_DRIFT;
            }
            final String[] parts = e.getKey().split(":");
            byCitizen.computeIfAbsent(parts[0] + ":" + parts[1], k -> new ArrayList<>()).add(e.getKey());
            byCitizen.computeIfAbsent(parts[0] + ":" + parts[2], k -> new ArrayList<>()).add(e.getKey());
        }
        for (final List<String> keys : byCitizen.values())
        {
            if (keys.size() <= MAX_PER_CITIZEN)
            {
                continue;
            }
            keys.sort((x, y) -> Double.compare(Math.abs(pairs.getOrDefault(y, new double[] {0.5})[0] - 0.5),
                Math.abs(pairs.getOrDefault(x, new double[] {0.5})[0] - 0.5)));
            for (int i = MAX_PER_CITIZEN; i < keys.size(); i++)
            {
                final double[] v = pairs.get(keys.get(i));
                if (v != null && v[1] < FAMILY)
                {
                    pairs.remove(keys.get(i));
                }
            }
        }
    }

    /** A citizen's relationships, strongest first: other citizen id → affinity. */
    public List<Map.Entry<Integer, Double>> of(final int colony, final int citizen)
    {
        final List<Map.Entry<Integer, Double>> out = new ArrayList<>();
        final String prefix = colony + ":";
        for (final Map.Entry<String, double[]> e : pairs.entrySet())
        {
            if (!e.getKey().startsWith(prefix))
            {
                continue;
            }
            final String[] parts = e.getKey().split(":");
            final int a = Integer.parseInt(parts[1]);
            final int b = Integer.parseInt(parts[2]);
            if (a == citizen || b == citizen)
            {
                out.add(Map.entry(a == citizen ? b : a, e.getValue()[0]));
            }
        }
        out.sort((x, y) -> Double.compare(y.getValue(), x.getValue()));
        return out;
    }

    /** Moves a citizen's relationships to a new id (a traveler recruited into a new citizen record). */
    public void rename(final int colony, final int from, final int to)
    {
        final Map<String, double[]> moved = new HashMap<>();
        final Iterator<Map.Entry<String, double[]>> it = pairs.entrySet().iterator();
        final String prefix = colony + ":";
        while (it.hasNext())
        {
            final Map.Entry<String, double[]> e = it.next();
            if (!e.getKey().startsWith(prefix))
            {
                continue;
            }
            final String[] parts = e.getKey().split(":");
            final int a = Integer.parseInt(parts[1]);
            final int b = Integer.parseInt(parts[2]);
            if (a == from || b == from)
            {
                it.remove();
                final int other = a == from ? b : a;
                moved.put(key(colony, to, other), e.getValue());
            }
        }
        pairs.putAll(moved);
    }

    public int size()
    {
        return pairs.size();
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        pairs.forEach((k, v) -> t.put(k, CareerRecord.doubles(v)));
        return t;
    }

    public static Relationships load(final CompoundTag t)
    {
        final Relationships r = new Relationships();
        for (final String k : t.getAllKeys())
        {
            final double[] v = CareerRecord.readDoubles(t.getList(k, net.minecraft.nbt.Tag.TAG_DOUBLE));
            if (v.length == 3)
            {
                r.pairs.put(k, v);
            }
        }
        return r;
    }
}
