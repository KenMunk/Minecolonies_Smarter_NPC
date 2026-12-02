package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;

import javax.annotation.Nullable;
import java.util.UUID;

/** A guard's demand that a hut take down a recipe it isn't licensed for. */
public final class Citation
{
    public enum State
    {
        /** Demand made; waiting for the recipe to come down before the deadline. */
        ISSUED,
        /** The recipe was taken down (by the hut's worker or the player). */
        COMPLIED,
        /** Deadline passed: the guard switched the recipe off. The player can switch it back on (and be cited again). */
        SUSPENDED,
        /** Deadline passed: the guard removed the recipe. */
        REVOKED,
        /** The player granted the hut a license for this recipe. */
        LICENSED;

        public boolean open()
        {
            return this == ISSUED;
        }
    }

    public final int id;
    public final int colonyId;
    public final BlockPos building;
    public final UUID recipeId;
    public final String itemName;
    public final String hutKey;
    /** Translation key of the hut with the stronger claim, or "" if the recipe is simply outside the hut's trade. */
    public final String ownerKey;
    public final String guardName;
    public final boolean playerTaught;
    public final long issuedTick;
    public final long deadlineTick;
    public State state = State.ISSUED;
    public long closedTick;
    @Nullable
    public BlockPos signPos;

    public Citation(final int id, final int colonyId, final BlockPos building, final UUID recipeId, final String itemName, final String hutKey,
        final String ownerKey, final String guardName, final boolean playerTaught, final long issuedTick, final long deadlineTick)
    {
        this.id = id;
        this.colonyId = colonyId;
        this.building = building;
        this.recipeId = recipeId;
        this.itemName = itemName;
        this.hutKey = hutKey;
        this.ownerKey = ownerKey;
        this.guardName = guardName;
        this.playerTaught = playerTaught;
        this.issuedTick = issuedTick;
        this.deadlineTick = deadlineTick;
    }

    /** Key for licenses and dedupe: one hut, one recipe. */
    public static String key(final int colonyId, final BlockPos building, final UUID recipeId)
    {
        return colonyId + "|" + building.asLong() + "|" + recipeId;
    }

    public String key()
    {
        return key(colonyId, building, recipeId);
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putInt("id", id);
        t.putInt("colony", colonyId);
        t.put("building", NbtUtils.writeBlockPos(building));
        t.putUUID("recipe", recipeId);
        t.putString("item", itemName);
        t.putString("hut", hutKey);
        t.putString("owner", ownerKey);
        t.putString("guard", guardName);
        t.putBoolean("player", playerTaught);
        t.putLong("issued", issuedTick);
        t.putLong("deadline", deadlineTick);
        t.putString("state", state.name());
        t.putLong("closed", closedTick);
        if (signPos != null)
        {
            t.put("sign", NbtUtils.writeBlockPos(signPos));
        }
        return t;
    }

    public static Citation load(final CompoundTag t)
    {
        final Citation c = new Citation(t.getInt("id"), t.getInt("colony"), NbtUtils.readBlockPos(t, "building").orElse(BlockPos.ZERO),
            t.getUUID("recipe"), t.getString("item"), t.getString("hut"), t.getString("owner"), t.getString("guard"),
            t.getBoolean("player"), t.getLong("issued"), t.getLong("deadline"));
        try
        {
            c.state = State.valueOf(t.getString("state"));
        }
        catch (final IllegalArgumentException e)
        {
            c.state = State.ISSUED;
        }
        c.closedTick = t.getLong("closed");
        c.signPos = NbtUtils.readBlockPos(t, "sign").orElse(null);
        return c;
    }
}
