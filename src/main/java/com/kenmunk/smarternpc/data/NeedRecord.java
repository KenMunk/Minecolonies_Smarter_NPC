package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * A colony need: a MineColonies request that nobody in the colony could fill (it reached the player).
 * The id is what appears on signs (#17) and in chat buttons.
 */
public final class NeedRecord
{
    public enum State
    {
        OPEN, LEARNING, DONE, FAILED
    }

    public final int id;
    public final int colonyId;
    public final UUID requestId;
    public final String itemName;
    public final int count;
    public final BlockPos requesterBuilding;
    public final int requesterCitizenId;
    public final String requesterName;
    public final long createdTick;

    public State state = State.OPEN;
    public long stateTick;
    public String claimedBy = "";
    /** The board sign showing this need, if it has been posted. */
    @Nullable
    public BlockPos signPos;
    /** True while MineColonies still has the request assigned to the player. */
    public boolean atPlayer = true;
    public long lastAnnouncedTick;
    /** Registry id of the requested item ("" for needs saved by older versions). */
    public String itemId = "";
    /** Not saved: last time the requester was sent to post this, so a full board doesn't cause endless trips. */
    public long lastPostRequestTick = Long.MIN_VALUE / 2;

    public NeedRecord(final int id, final int colonyId, final UUID requestId, final String itemName, final int count,
        final BlockPos requesterBuilding, final int requesterCitizenId, final String requesterName, final long createdTick)
    {
        this.id = id;
        this.colonyId = colonyId;
        this.requestId = requestId;
        this.itemName = itemName;
        this.count = count;
        this.requesterBuilding = requesterBuilding;
        this.requesterCitizenId = requesterCitizenId;
        this.requesterName = requesterName;
        this.createdTick = createdTick;
        this.stateTick = createdTick;
    }

    public boolean isActive()
    {
        return state == State.OPEN || state == State.LEARNING;
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putInt("id", id);
        t.putInt("colony", colonyId);
        t.putUUID("request", requestId);
        t.putString("item", itemName);
        t.putInt("count", count);
        t.put("building", NbtUtils.writeBlockPos(requesterBuilding));
        t.putInt("citizen", requesterCitizenId);
        t.putString("requester", requesterName);
        t.putLong("created", createdTick);
        t.putString("state", state.name());
        t.putLong("stateTick", stateTick);
        t.putString("claimedBy", claimedBy);
        if (signPos != null)
        {
            t.put("sign", NbtUtils.writeBlockPos(signPos));
        }
        t.putBoolean("atPlayer", atPlayer);
        t.putString("itemId", itemId);
        return t;
    }

    public static NeedRecord load(final CompoundTag t)
    {
        final NeedRecord n = new NeedRecord(t.getInt("id"), t.getInt("colony"), t.getUUID("request"), t.getString("item"),
            t.getInt("count"), NbtUtils.readBlockPos(t, "building").orElse(BlockPos.ZERO), t.getInt("citizen"),
            t.getString("requester"), t.getLong("created"));
        try
        {
            n.state = State.valueOf(t.getString("state"));
        }
        catch (final IllegalArgumentException e)
        {
            n.state = State.FAILED;
        }
        n.stateTick = t.getLong("stateTick");
        n.claimedBy = t.getString("claimedBy");
        n.signPos = NbtUtils.readBlockPos(t, "sign").orElse(null);
        n.atPlayer = t.getBoolean("atPlayer");
        n.itemId = t.getString("itemId");
        return n;
    }
}
