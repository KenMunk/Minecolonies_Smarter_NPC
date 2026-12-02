package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A Need Board: an anchor sign plus the player-placed sign slots around it. */
public final class BoardRecord
{
    public final String dimension;
    public final BlockPos anchor;
    public int colonyId;
    /** Usable slot signs, nearest to the anchor first. Refreshed on every board scan. */
    public final List<BlockPos> slots = new ArrayList<>();
    /** What each managed slot currently shows. Slots without an entry are blank. */
    public final Map<BlockPos, SignAssignment> assignments = new LinkedHashMap<>();
    public long lastSeenTick;
    /** The colony journal's lectern near the board, if the player placed one. */
    @javax.annotation.Nullable
    public BlockPos lecternPos;
    /** Chiseled bookshelves near the board: the colony library, where full volumes are kept. Nearest first. */
    public final List<BlockPos> shelves = new ArrayList<>();

    public BoardRecord(final String dimension, final BlockPos anchor, final int colonyId)
    {
        this.dimension = dimension;
        this.anchor = anchor;
        this.colonyId = colonyId;
    }

    public int freeSlotCount()
    {
        int free = 0;
        for (final BlockPos p : slots)
        {
            if (!assignments.containsKey(p))
            {
                free++;
            }
        }
        return free;
    }

    public long countAssigned(final SignAssignment.Kind kind)
    {
        return assignments.values().stream().filter(a -> a.kind() == kind).count();
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putString("dim", dimension);
        t.put("anchor", NbtUtils.writeBlockPos(anchor));
        t.putInt("colony", colonyId);
        t.putLong("seen", lastSeenTick);
        if (lecternPos != null)
        {
            t.put("lectern", NbtUtils.writeBlockPos(lecternPos));
        }
        final ListTag shelfList = new ListTag();
        shelves.forEach(p -> shelfList.add(NbtUtils.writeBlockPos(p)));
        t.put("shelves", shelfList);
        final ListTag slotList = new ListTag();
        for (final BlockPos p : slots)
        {
            slotList.add(NbtUtils.writeBlockPos(p));
        }
        t.put("slots", slotList);
        final ListTag assigned = new ListTag();
        for (final Map.Entry<BlockPos, SignAssignment> e : assignments.entrySet())
        {
            final CompoundTag a = e.getValue().save();
            a.put("pos", NbtUtils.writeBlockPos(e.getKey()));
            assigned.add(a);
        }
        t.put("assigned", assigned);
        return t;
    }

    public static BoardRecord load(final CompoundTag t)
    {
        final BoardRecord b = new BoardRecord(t.getString("dim"), NbtUtils.readBlockPos(t, "anchor").orElse(BlockPos.ZERO), t.getInt("colony"));
        b.lastSeenTick = t.getLong("seen");
        b.lecternPos = NbtUtils.readBlockPos(t, "lectern").orElse(null);
        final CompoundTag holder = new CompoundTag();
        for (final Tag slot : t.getList("slots", Tag.TAG_INT_ARRAY))
        {
            holder.put("p", slot);
            NbtUtils.readBlockPos(holder, "p").ifPresent(b.slots::add);
        }
        for (final Tag shelf : t.getList("shelves", Tag.TAG_INT_ARRAY))
        {
            holder.put("p", shelf);
            NbtUtils.readBlockPos(holder, "p").ifPresent(b.shelves::add);
        }
        for (final Tag a : t.getList("assigned", Tag.TAG_COMPOUND))
        {
            final CompoundTag at = (CompoundTag) a;
            NbtUtils.readBlockPos(at, "pos").ifPresent(pos -> b.assignments.put(pos, SignAssignment.load(at)));
        }
        return b;
    }
}
