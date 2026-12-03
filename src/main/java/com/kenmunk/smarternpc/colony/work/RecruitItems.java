package com.kenmunk.smarternpc.colony.work;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.brain.Calling;
import com.kenmunk.smarternpc.brain.Pricing;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.GsonHelper;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * MineColonies' recruitment items ({@code data/<ns>/colony/recruitment_items/*.json}: item + rarity 1–9), read with this
 * mod's own reload listener so modpack edits apply. Prices to stay, crew wages and hazard pay are all paid in these.
 * Also loads the callings table ({@code data/<ns>/callings/*.json}).
 */
public final class RecruitItems
{
    private static volatile Map<Integer, List<Item>> byTier = Map.of();
    private static volatile Map<Item, Integer> tierOf = Map.of();
    private static final Gson GSON = new GsonBuilder().create();

    private RecruitItems()
    {
    }

    /** Items at this tier, or the nearest tier that has any (emeralds if nothing is loaded). */
    public static List<Item> at(final int tier)
    {
        final Map<Integer, List<Item>> m = byTier;
        for (int d = 0; d <= Pricing.MAX_TIER; d++)
        {
            for (final int t : new int[] {tier - d, tier + d})
            {
                final List<Item> l = m.get(t);
                if (l != null && !l.isEmpty())
                {
                    return l;
                }
            }
        }
        return List.of(Items.EMERALD);
    }

    /** The item at this tier the colony holds most of (by {@code stock}), so it can usually pay without the player. */
    public static Item pick(final int tier, final ToIntFunction<Item> stock)
    {
        Item best = null;
        int bestCount = -1;
        for (final Item i : at(tier))
        {
            final int n = stock.applyAsInt(i);
            if (n > bestCount)
            {
                best = i;
                bestCount = n;
            }
        }
        return best == null ? Items.EMERALD : best;
    }

    /** How many recruitment items were read (0 before the first datapack load). */
    public static int size()
    {
        return tierOf.size();
    }

    /** The tier of a recruit-cost item (5 when unknown). */
    public static int tierOf(final Item item)
    {
        return tierOf.getOrDefault(item, 5);
    }

    public static Item item(final String id)
    {
        final ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? Items.EMERALD : BuiltInRegistries.ITEM.get(rl);
    }

    public static String id(final Item item)
    {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    /** Reads MineColonies' recruitment items. */
    public static final class Listener extends SimpleJsonResourceReloadListener
    {
        public Listener()
        {
            super(GSON, "colony/recruitment_items");
        }

        @Override
        protected void apply(final Map<ResourceLocation, JsonElement> entries, final ResourceManager manager, final ProfilerFiller profiler)
        {
            final Map<Integer, List<Item>> tiers = new HashMap<>();
            final Map<Item, Integer> items = new HashMap<>();
            for (final JsonElement e : entries.values())
            {
                if (!e.isJsonObject())
                {
                    continue;
                }
                try
                {
                    final JsonObject o = e.getAsJsonObject();
                    final Item item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(GsonHelper.getAsString(o, "item")));
                    final int rarity = GsonHelper.getAsInt(o, "rarity");
                    if (item == Items.AIR || rarity < Pricing.MIN_TIER || rarity > Pricing.MAX_TIER)
                    {
                        continue;
                    }
                    tiers.computeIfAbsent(rarity, k -> new ArrayList<>()).add(item);
                    items.put(item, rarity);
                }
                catch (final RuntimeException ex)
                {
                    SmarterNpc.LOGGER.warn("[smarternpc] Skipping a recruitment item entry: {}", ex.getMessage());
                }
            }
            byTier = tiers;
            tierOf = items;
            SmarterNpc.LOGGER.info("[smarternpc] Read {} recruitment items in {} tiers (prices to stay, wages, hazard pay)", items.size(), tiers.size());
        }
    }

    /** Reads the callings table: {"jobs": {"farmer": "fields"}, "skills": {"strength": "stone"}}. */
    public static final class CallingsListener extends SimpleJsonResourceReloadListener
    {
        public CallingsListener()
        {
            super(GSON, "callings");
        }

        @Override
        protected void apply(final Map<ResourceLocation, JsonElement> entries, final ResourceManager manager, final ProfilerFiller profiler)
        {
            final Map<String, Calling> jobs = new HashMap<>();
            final Map<String, Calling> skills = new HashMap<>();
            for (final JsonElement e : entries.values())
            {
                if (!e.isJsonObject())
                {
                    continue;
                }
                final JsonObject o = e.getAsJsonObject();
                read(GsonHelper.getAsJsonObject(o, "jobs", new JsonObject()), jobs);
                read(GsonHelper.getAsJsonObject(o, "skills", new JsonObject()), skills);
            }
            Calling.reload(jobs, skills);
        }

        private static void read(final JsonObject o, final Map<String, Calling> into)
        {
            for (final Map.Entry<String, JsonElement> e : o.entrySet())
            {
                final Calling c = Calling.parse(e.getValue().getAsString());
                if (c != null)
                {
                    String key = e.getKey().toLowerCase(Locale.ROOT);
                    final int colon = key.indexOf(':');
                    if (colon >= 0)
                    {
                        key = key.substring(colon + 1);
                    }
                    into.put(key, c);
                }
            }
        }
    }
}
