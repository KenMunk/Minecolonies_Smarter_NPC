package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A need several colonists share that the player hasn't met: one item, everyone who asked for it, and how far the
 * colony has escalated (grumbling, a petition, a protest).
 */
public final class Grievance
{
    public enum Stage
    {
        /** The colonists talk about it among themselves. */
        GRUMBLING,
        /** A petition is up on the board. */
        PETITION,
        /** A protest is under way. */
        PROTEST,
        /** The player promised to deliver; waiting until the promise runs out. */
        PROMISED,
        /** The need was met (or went away). */
        RESOLVED
    }

    public final int id;
    public final int colonyId;
    /** Registry id of the item (or its name when there's no single item). */
    public final String itemKey;
    public final String itemName;
    public final long firstTick;
    public final int firstSession;
    public Stage stage = Stage.GRUMBLING;
    public long stageTick;
    /** Colonists who share it: requesters and those whose hut requested it. */
    public final Set<Integer> affected = new LinkedHashSet<>();
    /** Colonists who heard of it and sympathize. */
    public final Set<Integer> sympathizers = new LinkedHashSet<>();
    /** Grievance-brain decision id -> the option it chose, still waiting for an outcome. */
    public final java.util.Map<Long, String> openDecisions = new java.util.LinkedHashMap<>();
    /** Decision ids of the colonists who chose PROTEST in the latest council, for the protest's own outcome. */
    public final List<Long> protestDecisions = new ArrayList<>();
    public int protests;
    public int brokenPromises;
    public long promiseUntil;
    public long lastCouncilTick = Long.MIN_VALUE / 2;
    @Nullable
    public BlockPos signPos;
    public long resolvedTick;

    public Grievance(final int id, final int colonyId, final String itemKey, final String itemName, final long firstTick, final int firstSession)
    {
        this.id = id;
        this.colonyId = colonyId;
        this.itemKey = itemKey;
        this.itemName = itemName;
        this.firstTick = firstTick;
        this.firstSession = firstSession;
        this.stageTick = firstTick;
    }

    public boolean active()
    {
        return stage != Stage.RESOLVED;
    }

    public int shared()
    {
        final Set<Integer> all = new LinkedHashSet<>(affected);
        all.addAll(sympathizers);
        return all.size();
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putInt("id", id);
        t.putInt("colony", colonyId);
        t.putString("item", itemKey);
        t.putString("name", itemName);
        t.putLong("first", firstTick);
        t.putInt("session", firstSession);
        t.putString("stage", stage.name());
        t.putLong("stageTick", stageTick);
        t.putIntArray("affected", affected.stream().mapToInt(Integer::intValue).toArray());
        t.putIntArray("sympathizers", sympathizers.stream().mapToInt(Integer::intValue).toArray());
        final CompoundTag open = new CompoundTag();
        openDecisions.forEach((id, opt) -> open.putString(String.valueOf(id), opt));
        t.put("open", open);
        t.put("protestDecisions", longs(protestDecisions));
        t.putInt("protests", protests);
        t.putInt("broken", brokenPromises);
        t.putLong("promise", promiseUntil);
        t.putLong("council", lastCouncilTick);
        t.putLong("resolved", resolvedTick);
        if (signPos != null)
        {
            t.put("sign", NbtUtils.writeBlockPos(signPos));
        }
        return t;
    }

    public static Grievance load(final CompoundTag t)
    {
        final Grievance g = new Grievance(t.getInt("id"), t.getInt("colony"), t.getString("item"), t.getString("name"), t.getLong("first"),
            t.getInt("session"));
        try
        {
            g.stage = Stage.valueOf(t.getString("stage"));
        }
        catch (final IllegalArgumentException e)
        {
            g.stage = Stage.GRUMBLING;
        }
        g.stageTick = t.getLong("stageTick");
        for (final int i : t.getIntArray("affected"))
        {
            g.affected.add(i);
        }
        for (final int i : t.getIntArray("sympathizers"))
        {
            g.sympathizers.add(i);
        }
        final CompoundTag open = t.getCompound("open");
        for (final String key : open.getAllKeys())
        {
            try
            {
                g.openDecisions.put(Long.parseLong(key), open.getString(key));
            }
            catch (final NumberFormatException ignored)
            {
                // skip
            }
        }
        readLongs(t.getList("protestDecisions", Tag.TAG_LONG), g.protestDecisions);
        g.protests = t.getInt("protests");
        g.brokenPromises = t.getInt("broken");
        g.promiseUntil = t.getLong("promise");
        g.lastCouncilTick = t.getLong("council");
        g.resolvedTick = t.getLong("resolved");
        g.signPos = NbtUtils.readBlockPos(t, "sign").orElse(null);
        return g;
    }

    private static ListTag longs(final List<Long> values)
    {
        final ListTag l = new ListTag();
        values.forEach(v -> l.add(LongTag.valueOf(v)));
        return l;
    }

    private static void readLongs(final ListTag l, final List<Long> into)
    {
        for (int i = 0; i < l.size(); i++)
        {
            if (l.get(i) instanceof LongTag lt)
            {
                into.add(lt.getAsLong());
            }
        }
    }
}
