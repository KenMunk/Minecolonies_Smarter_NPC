package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;

/**
 * What a board slot sign currently shows.
 *
 * @param kind     NEED (covers [Need]/[Learning]/[Done] for one need), CAN_MAKE, or NOTICE (a guard's citation)
 * @param needId   the need shown, for NEED; the citation id, for NOTICE
 * @param building the crafting building shown, for CAN_MAKE
 */
public record SignAssignment(Kind kind, int colonyId, int needId, BlockPos building)
{
    public enum Kind
    {
        NEED, CAN_MAKE, NOTICE, PETITION, HIRING, SEEKING, CREW
    }

    public static SignAssignment petition(final int colonyId, final int grievanceId)
    {
        return new SignAssignment(Kind.PETITION, colonyId, grievanceId, BlockPos.ZERO);
    }

    public static SignAssignment notice(final int colonyId, final int citationId, final BlockPos building)
    {
        return new SignAssignment(Kind.NOTICE, colonyId, citationId, building);
    }

    public static SignAssignment need(final int colonyId, final int needId)
    {
        return new SignAssignment(Kind.NEED, colonyId, needId, BlockPos.ZERO);
    }

    public static SignAssignment canMake(final int colonyId, final BlockPos building)
    {
        return new SignAssignment(Kind.CAN_MAKE, colonyId, -1, building);
    }

    /** An opening in a hut (Feature 2): needId is the hiring window id, building the hut. */
    public static SignAssignment hiring(final int colonyId, final int windowId, final BlockPos hut)
    {
        return new SignAssignment(Kind.HIRING, colonyId, windowId, hut);
    }

    /** A worker looking for a place in its calling (Feature 2): needId is the citizen id. */
    public static SignAssignment seeking(final int colonyId, final int citizenId)
    {
        return new SignAssignment(Kind.SEEKING, colonyId, citizenId, BlockPos.ZERO);
    }

    /** A builder's crew offer or crew (Feature 3): building is the Builder's Hut. */
    public static SignAssignment crew(final int colonyId, final BlockPos hut)
    {
        return new SignAssignment(Kind.CREW, colonyId, -1, hut);
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putString("kind", kind.name());
        t.putInt("colony", colonyId);
        t.putInt("need", needId);
        t.put("building", NbtUtils.writeBlockPos(building));
        return t;
    }

    public static SignAssignment load(final CompoundTag t)
    {
        Kind kind;
        try
        {
            kind = Kind.valueOf(t.getString("kind"));
        }
        catch (final IllegalArgumentException e)
        {
            kind = Kind.NEED;
        }
        return new SignAssignment(kind, t.getInt("colony"), t.getInt("need"), NbtUtils.readBlockPos(t, "building").orElse(BlockPos.ZERO));
    }
}
