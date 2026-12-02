package com.kenmunk.smarternpc.data;

import net.minecraft.nbt.CompoundTag;

/**
 * How appreciated a citizen feels, in [0, 1]. Raised by the player's thanks (with diminishing returns within a day)
 * and fading slowly when nobody says thank you.
 */
public final class Goodwill
{
    /** Fraction kept per in-game day without thanks. */
    public static final double DAILY_RETENTION = 0.93;

    public double value;
    public long lastThankTick = Long.MIN_VALUE / 2;
    public long day = -1;
    public int thanksToday;
    public int total;

    /** Applies the fade since the last update and returns the current value. */
    public double current(final long now)
    {
        final long today = now / 24000L;
        if (day >= 0 && today > day)
        {
            value *= Math.pow(DAILY_RETENTION, today - day);
            thanksToday = 0;
        }
        day = today;
        return value;
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putDouble("v", value);
        t.putLong("last", lastThankTick);
        t.putLong("day", day);
        t.putInt("today", thanksToday);
        t.putInt("total", total);
        return t;
    }

    public static Goodwill load(final CompoundTag t)
    {
        final Goodwill g = new Goodwill();
        g.value = t.getDouble("v");
        g.lastThankTick = t.getLong("last");
        g.day = t.getLong("day");
        g.thanksToday = t.getInt("today");
        g.total = t.getInt("total");
        return g;
    }
}
