package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Builder crews (Feature 3): open contracts, each builder's purse (wages on hand; never returned), and each colony's
 * record of wage requests filled or refused.
 */
public final class CrewData
{
    public enum State
    {
        OFFERED, WAITING_FOR_WAGES, WORKING, ENDED
    }

    public static final class Contract
    {
        public final int colonyId;
        public final BlockPos hut;
        public int builderId;
        public BlockPos site = BlockPos.ZERO;
        public int orderSize;
        /** helper id → is a traveler */
        public final Map<Integer, Boolean> helpers = new LinkedHashMap<>();
        /** helper id → items per day */
        public final Map<Integer, Integer> dayWage = new LinkedHashMap<>();
        public String wageItem = "";
        public int wageTier = 1;
        public State state = State.OFFERED;
        @Nullable
        public UUID request;
        public int requested;
        public long requestTick;
        public long decisionId = -1;
        public long startTick;
        public int daysWorked;
        public int itemsPaid;
        public double ticksSaved;
        public long lastPayDay = -1;
        public long workingDay = -1;
        public int unpaid;
        /** While OFFERED: volunteers so far (id → is a traveler), from chat and the [Crew] sign. */
        public final Map<Integer, Boolean> volunteers = new LinkedHashMap<>();
        public long offerTick;

        public Contract(final int colonyId, final BlockPos hut)
        {
            this.colonyId = colonyId;
            this.hut = hut;
        }

        public int wagePerDay()
        {
            return dayWage.values().stream().mapToInt(Integer::intValue).sum();
        }

        public CompoundTag save()
        {
            final CompoundTag t = new CompoundTag();
            t.putInt("colony", colonyId);
            t.put("hut", NbtUtils.writeBlockPos(hut));
            t.putInt("builder", builderId);
            t.put("site", NbtUtils.writeBlockPos(site));
            t.putInt("size", orderSize);
            final ListTag hl = new ListTag();
            helpers.forEach((id, traveler) -> {
                final CompoundTag h = new CompoundTag();
                h.putInt("id", id);
                h.putBoolean("traveler", traveler);
                h.putInt("wage", dayWage.getOrDefault(id, 1));
                hl.add(h);
            });
            t.put("helpers", hl);
            t.putString("item", wageItem);
            t.putInt("tier", wageTier);
            t.putString("state", state.name());
            if (request != null)
            {
                t.putUUID("request", request);
            }
            t.putInt("requested", requested);
            t.putLong("requestTick", requestTick);
            t.putLong("decision", decisionId);
            t.putLong("start", startTick);
            t.putInt("days", daysWorked);
            t.putInt("paid", itemsPaid);
            t.putDouble("saved", ticksSaved);
            t.putLong("payDay", lastPayDay);
            t.putLong("workingDay", workingDay);
            t.putInt("unpaid", unpaid);
            final ListTag vl = new ListTag();
            volunteers.forEach((id, traveler) -> {
                final CompoundTag v = new CompoundTag();
                v.putInt("id", id);
                v.putBoolean("traveler", traveler);
                vl.add(v);
            });
            t.put("volunteers", vl);
            t.putLong("offer", offerTick);
            return t;
        }

        public static Contract load(final CompoundTag t)
        {
            final Contract c = new Contract(t.getInt("colony"), NbtUtils.readBlockPos(t, "hut").orElse(BlockPos.ZERO));
            c.builderId = t.getInt("builder");
            c.site = NbtUtils.readBlockPos(t, "site").orElse(BlockPos.ZERO);
            c.orderSize = t.getInt("size");
            for (final Tag x : t.getList("helpers", Tag.TAG_COMPOUND))
            {
                final CompoundTag h = (CompoundTag) x;
                c.helpers.put(h.getInt("id"), h.getBoolean("traveler"));
                c.dayWage.put(h.getInt("id"), Math.max(1, h.getInt("wage")));
            }
            c.wageItem = t.getString("item");
            c.wageTier = Math.max(1, t.getInt("tier"));
            try
            {
                c.state = State.valueOf(t.getString("state"));
            }
            catch (final IllegalArgumentException e)
            {
                c.state = State.ENDED;
            }
            c.request = t.hasUUID("request") ? t.getUUID("request") : null;
            c.requested = t.getInt("requested");
            c.requestTick = t.getLong("requestTick");
            c.decisionId = t.getLong("decision");
            c.startTick = t.getLong("start");
            c.daysWorked = t.getInt("days");
            c.itemsPaid = t.getInt("paid");
            c.ticksSaved = t.getDouble("saved");
            c.lastPayDay = t.getLong("payDay");
            c.workingDay = t.getLong("workingDay");
            c.unpaid = t.getInt("unpaid");
            for (final Tag x : t.getList("volunteers", Tag.TAG_COMPOUND))
            {
                c.volunteers.put(((CompoundTag) x).getInt("id"), ((CompoundTag) x).getBoolean("traveler"));
            }
            c.offerTick = t.getLong("offer");
            return c;
        }
    }

    /** Wages on hand at a Builder's Hut. The items no longer exist in the world; they are only a count. */
    public static final class Purse
    {
        public String item = "";
        public int count;
    }

    /** builder hut key → contract */
    public final Map<String, Contract> contracts = new LinkedHashMap<>();
    /** builder hut key → purse */
    public final Map<String, Purse> purses = new LinkedHashMap<>();
    /** colony → {wage requests filled, wage requests refused} */
    public final Map<Integer, int[]> payRecord = new LinkedHashMap<>();

    public static String hutKey(final int colony, final BlockPos hut)
    {
        return colony + "|" + hut.getX() + "," + hut.getY() + "," + hut.getZ();
    }

    public Purse purse(final int colony, final BlockPos hut)
    {
        return purses.computeIfAbsent(hutKey(colony, hut), k -> new Purse());
    }

    public double payReliability(final int colony)
    {
        final int[] r = payRecord.get(colony);
        return r == null || r[0] + r[1] == 0 ? 0.5 : (double) r[0] / (r[0] + r[1]);
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        final ListTag cl = new ListTag();
        contracts.values().forEach(c -> cl.add(c.save()));
        t.put("contracts", cl);
        final CompoundTag pt = new CompoundTag();
        purses.forEach((k, p) -> {
            final CompoundTag x = new CompoundTag();
            x.putString("item", p.item);
            x.putInt("count", p.count);
            pt.put(k, x);
        });
        t.put("purses", pt);
        final CompoundTag rt = new CompoundTag();
        payRecord.forEach((k, v) -> rt.putIntArray(String.valueOf(k), v));
        t.put("record", rt);
        return t;
    }

    public static CrewData load(final CompoundTag t)
    {
        final CrewData d = new CrewData();
        for (final Tag x : t.getList("contracts", Tag.TAG_COMPOUND))
        {
            final Contract c = Contract.load((CompoundTag) x);
            if (c.state != State.ENDED)
            {
                d.contracts.put(hutKey(c.colonyId, c.hut), c);
            }
        }
        final CompoundTag pt = t.getCompound("purses");
        for (final String k : pt.getAllKeys())
        {
            final Purse p = new Purse();
            p.item = pt.getCompound(k).getString("item");
            p.count = pt.getCompound(k).getInt("count");
            d.purses.put(k, p);
        }
        final CompoundTag rt = t.getCompound("record");
        for (final String k : rt.getAllKeys())
        {
            try
            {
                final int[] v = rt.getIntArray(k);
                if (v.length == 2)
                {
                    d.payRecord.put(Integer.parseInt(k), v);
                }
            }
            catch (final NumberFormatException ignored)
            {
                // skip
            }
        }
        return d;
    }
}
