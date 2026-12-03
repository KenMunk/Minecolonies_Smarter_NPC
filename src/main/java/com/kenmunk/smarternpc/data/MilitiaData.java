package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Militia (Feature 4) state that outlives a raid: hazard pay still owed, and each colony's record of past musters.
 * (A muster in progress isn't saved: militia stand down when the server stops.)
 */
public final class MilitiaData
{
    /** Hazard pay a guard's building owes after a raid. Paid items are destroyed. */
    public static final class Debt
    {
        public final int colonyId;
        public final BlockPos guardHut;
        public int guardId;
        public String item = "";
        public int tier = 1;
        /** member id → count (living members) */
        public final Map<Integer, Integer> members = new LinkedHashMap<>();
        /** family member id → count (death benefits for the fallen) */
        public final Map<Integer, Integer> families = new LinkedHashMap<>();
        /** members who were travelers */
        public final List<Integer> travelers = new ArrayList<>();
        @Nullable
        public UUID request;
        public long dueBy;
        public long decisionId = -1;

        public Debt(final int colonyId, final BlockPos guardHut)
        {
            this.colonyId = colonyId;
            this.guardHut = guardHut;
        }

        public int total()
        {
            return members.values().stream().mapToInt(Integer::intValue).sum() + families.values().stream().mapToInt(Integer::intValue).sum();
        }

        public CompoundTag save()
        {
            final CompoundTag t = new CompoundTag();
            t.putInt("colony", colonyId);
            t.put("hut", NbtUtils.writeBlockPos(guardHut));
            t.putInt("guard", guardId);
            t.putString("item", item);
            t.putInt("tier", tier);
            t.put("members", map(members));
            t.put("families", map(families));
            t.putIntArray("travelers", travelers.stream().mapToInt(Integer::intValue).toArray());
            if (request != null)
            {
                t.putUUID("request", request);
            }
            t.putLong("due", dueBy);
            t.putLong("decision", decisionId);
            return t;
        }

        public static Debt load(final CompoundTag t)
        {
            final Debt d = new Debt(t.getInt("colony"), NbtUtils.readBlockPos(t, "hut").orElse(BlockPos.ZERO));
            d.guardId = t.getInt("guard");
            d.item = t.getString("item");
            d.tier = Math.max(1, t.getInt("tier"));
            readMap(t.getCompound("members"), d.members);
            readMap(t.getCompound("families"), d.families);
            for (final int i : t.getIntArray("travelers"))
            {
                d.travelers.add(i);
            }
            d.request = t.hasUUID("request") ? t.getUUID("request") : null;
            d.dueBy = t.getLong("due");
            d.decisionId = t.getLong("decision");
            return d;
        }
    }

    public final List<Debt> debts = new ArrayList<>();
    /** colony → {musters, members called, deaths, weapons lost, debts unpaid} */
    public final Map<Integer, int[]> record = new LinkedHashMap<>();

    public int[] record(final int colony)
    {
        return record.computeIfAbsent(colony, k -> new int[5]);
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        final ListTag dl = new ListTag();
        debts.forEach(d -> dl.add(d.save()));
        t.put("debts", dl);
        final CompoundTag rt = new CompoundTag();
        record.forEach((k, v) -> rt.putIntArray(String.valueOf(k), v));
        t.put("record", rt);
        return t;
    }

    public static MilitiaData load(final CompoundTag t)
    {
        final MilitiaData m = new MilitiaData();
        for (final Tag x : t.getList("debts", Tag.TAG_COMPOUND))
        {
            m.debts.add(Debt.load((CompoundTag) x));
        }
        final CompoundTag rt = t.getCompound("record");
        for (final String k : rt.getAllKeys())
        {
            try
            {
                final int[] v = rt.getIntArray(k);
                if (v.length == 5)
                {
                    m.record.put(Integer.parseInt(k), v);
                }
            }
            catch (final NumberFormatException ignored)
            {
                // skip
            }
        }
        return m;
    }

    static CompoundTag map(final Map<Integer, Integer> m)
    {
        final CompoundTag t = new CompoundTag();
        m.forEach((k, v) -> t.putInt(String.valueOf(k), v));
        return t;
    }

    static void readMap(final CompoundTag t, final Map<Integer, Integer> into)
    {
        for (final String k : t.getAllKeys())
        {
            try
            {
                into.put(Integer.parseInt(k), t.getInt(k));
            }
            catch (final NumberFormatException ignored)
            {
                // skip
            }
        }
    }
}
