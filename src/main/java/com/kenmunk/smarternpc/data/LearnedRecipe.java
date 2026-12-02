package com.kenmunk.smarternpc.data;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;

import java.util.UUID;

/**
 * Per-citizen tracking of a recipe the citizen learned. The recipe itself is stored in the building's
 * crafting module; this records who learned it, when, and how it went.
 */
public record LearnedRecipe(UUID recipeId, String recipeName, BlockPos building, long learnedTick, long decisionId)
{
    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putUUID("recipe", recipeId);
        t.putString("name", recipeName);
        t.put("building", NbtUtils.writeBlockPos(building));
        t.putLong("tick", learnedTick);
        t.putLong("decision", decisionId);
        return t;
    }

    public static LearnedRecipe load(final CompoundTag t)
    {
        return new LearnedRecipe(t.getUUID("recipe"), t.getString("name"),
            NbtUtils.readBlockPos(t, "building").orElse(BlockPos.ZERO), t.getLong("tick"), t.getLong("decision"));
    }
}
