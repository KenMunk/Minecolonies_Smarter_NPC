package com.kenmunk.smarternpc.brain;

/**
 * Prices in MineColonies' recruitment terms (the {@code colony/recruitment_items} datapack): a tier (rarity) from 1 to 9,
 * and a count of 5 · (10 − tier) items for a full recruit. MineColonies gives a recruit of tier t a skill level of
 * 15 + t²/2; inverting that prices a citizen by its skill.
 */
public final class Pricing
{
    public static final int MIN_TIER = 1;
    public static final int MAX_TIER = 9;

    private Pricing()
    {
    }

    /** The recruit tier whose recruits would have this skill level. */
    public static int tierForLevel(final double skillLevel)
    {
        if (skillLevel <= 15)
        {
            return MIN_TIER;
        }
        return clampTier((int) Math.round(Math.sqrt(2 * (skillLevel - 15))));
    }

    /** Items a full recruit of this tier costs. */
    public static int recruitCount(final int tier)
    {
        return 5 * (10 - clampTier(tier));
    }

    /** A share of a recruit's price (wages, hazard pay), at least one item. */
    public static int share(final int tier, final double share)
    {
        return Math.max(1, (int) Math.round(share * recruitCount(tier)));
    }

    /**
     * The price to stay (Feature 2): the base tier from skill, +1 when strongly unhappy, +1 per earlier payment, −1 when
     * the citizen feels appreciated.
     */
    public static int retentionTier(final double skillLevel, final double preferenceGap, final int timesRetained, final double goodwill)
    {
        int t = tierForLevel(skillLevel);
        if (preferenceGap > 0.4)
        {
            t++;
        }
        t += Math.max(0, timesRetained);
        if (goodwill >= 0.6)
        {
            t--;
        }
        return clampTier(t);
    }

    /** Tier weight for rewards: rarer items count more. */
    public static double weight(final int tier, final int count)
    {
        return count * (1.0 + (clampTier(tier) - 1) * 0.5) / 10.0;
    }

    public static int clampTier(final int t)
    {
        return Math.max(MIN_TIER, Math.min(MAX_TIER, t));
    }
}
