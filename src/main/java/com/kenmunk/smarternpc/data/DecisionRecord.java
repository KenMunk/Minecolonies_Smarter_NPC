package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Minecraft-side facts about one brain decision: who decided, about which need, and what they chose.
 * The brain's ledger holds the features and rewards under the same id.
 */
public final class DecisionRecord
{
    public final long id;
    public final int colonyId;
    public final int citizenId;
    public final String citizenName;
    public final int needId;
    public final boolean learn;
    /** Identifier of the learned recipe's token, for Undo. Null for DEFER. */
    @Nullable
    public final UUID recipeId;
    public final BlockPos building;
    public final String recipeName;
    /** Registry id of the recipe's output (LEARN) or the requested item (DEFER), for notes. */
    public final String itemId;
    /** For DEFER: how many ingredients the best LEARN option had on hand (missed-chance penalty). */
    public final double bestLearnCoverage;
    public final boolean helper;
    public final long openedTick;

    public boolean closed;
    public boolean playerRated;
    public boolean undone;

    public DecisionRecord(final long id, final int colonyId, final int citizenId, final String citizenName, final int needId,
        final boolean learn, @Nullable final UUID recipeId, final BlockPos building, final String recipeName,
        final String itemId, final double bestLearnCoverage, final boolean helper, final long openedTick)
    {
        this.id = id;
        this.colonyId = colonyId;
        this.citizenId = citizenId;
        this.citizenName = citizenName;
        this.needId = needId;
        this.learn = learn;
        this.recipeId = recipeId;
        this.building = building;
        this.recipeName = recipeName;
        this.itemId = itemId;
        this.bestLearnCoverage = bestLearnCoverage;
        this.helper = helper;
        this.openedTick = openedTick;
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putLong("id", id);
        t.putInt("colony", colonyId);
        t.putInt("citizen", citizenId);
        t.putString("name", citizenName);
        t.putInt("need", needId);
        t.putBoolean("learn", learn);
        if (recipeId != null)
        {
            t.putUUID("recipe", recipeId);
        }
        t.put("building", NbtUtils.writeBlockPos(building));
        t.putString("recipeName", recipeName);
        t.putString("itemId", itemId);
        t.putDouble("bestCoverage", bestLearnCoverage);
        t.putBoolean("helper", helper);
        t.putLong("opened", openedTick);
        t.putBoolean("closed", closed);
        t.putBoolean("rated", playerRated);
        t.putBoolean("undone", undone);
        return t;
    }

    public static DecisionRecord load(final CompoundTag t)
    {
        final DecisionRecord d = new DecisionRecord(t.getLong("id"), t.getInt("colony"), t.getInt("citizen"), t.getString("name"),
            t.getInt("need"), t.getBoolean("learn"), t.hasUUID("recipe") ? t.getUUID("recipe") : null,
            NbtUtils.readBlockPos(t, "building").orElse(BlockPos.ZERO), t.getString("recipeName"), t.getString("itemId"), t.getDouble("bestCoverage"),
            t.getBoolean("helper"), t.getLong("opened"));
        d.closed = t.getBoolean("closed");
        d.playerRated = t.getBoolean("rated");
        d.undone = t.getBoolean("undone");
        return d;
    }
}
