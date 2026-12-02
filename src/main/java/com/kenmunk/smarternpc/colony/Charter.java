package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.minecolonies.api.util.CraftingUtils;
import com.minecolonies.core.colony.buildings.modules.SimpleCraftingModule;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.Optional;

/**
 * Business validity: which hut may sell which product, the way a medieval town licensed its trades.
 * <p>
 * Each hut's claim to a recipe is graded:
 * <ol start="0">
 *     <li>none: MineColonies' own rule for the hut ({@code isRecipeCompatible}) rejects it;</li>
 *     <li>general-purpose: the Builder's/Miner's 2x2 module, which accepts any small recipe;</li>
 *     <li>specialist: a hut whose own rule covers the recipe (a Kitchen and food);</li>
 *     <li>chartered: a specialist whose datapack tags explicitly list the product.</li>
 * </ol>
 * A recipe is valid in a hut if the hut has a claim and no other hut in the colony (level 1 or more) has a stronger
 * one. Equal claims are a shared trade. Guards enforce this ({@link Enforcement}); colonists respect it when learning.
 */
public final class Charter
{
    public static final int NO_CLAIM = 0;
    public static final int GENERAL = 1;
    public static final int SPECIALIST = 2;
    public static final int CHARTERED = 3;

    /** @param owner the hut with the stronger claim, if the recipe competes with one */
    public record Verdict(boolean valid, @Nullable IBuilding owner, int claim, int ownerClaim)
    {
        static final Verdict VALID = new Verdict(true, null, GENERAL, NO_CLAIM);

        /** Why it isn't valid, for chat and notes. */
        public Component reason()
        {
            if (owner != null)
            {
                return Component.translatable("smarternpc.charter.competes", Component.translatable(owner.getBuildingDisplayName()));
            }
            return Component.translatable("smarternpc.charter.offtrade");
        }
    }

    private Charter()
    {
    }

    public static boolean isGeneralist(final ICraftingBuildingModule module)
    {
        return module instanceof SimpleCraftingModule;
    }

    /** MineColonies' own judgement of whether the hut can make this recipe. */
    public static boolean hutAllows(final ICraftingBuildingModule module, final IGenericRecipe recipe)
    {
        try
        {
            return module.isRecipeCompatible(recipe);
        }
        catch (final RuntimeException e)
        {
            return false;
        }
    }

    public static int claim(final ICraftingBuildingModule module, final IGenericRecipe recipe)
    {
        if (!hutAllows(module, recipe))
        {
            return NO_CLAIM;
        }
        if (isGeneralist(module))
        {
            return GENERAL;
        }
        try
        {
            final Optional<Boolean> tagged = CraftingUtils.isRecipeCompatibleBasedOnTags(recipe, module.getCustomRecipeKey());
            if (tagged.isPresent() && tagged.get())
            {
                return CHARTERED;
            }
        }
        catch (final RuntimeException ignored)
        {
            // no tag data for this crafter
        }
        return SPECIALIST;
    }

    public static Verdict judge(final IColony colony, final IBuilding own, final ICraftingBuildingModule module, final IGenericRecipe recipe)
    {
        final int mine = claim(module, recipe);
        if (mine == NO_CLAIM)
        {
            return new Verdict(false, null, NO_CLAIM, NO_CLAIM);
        }
        if (!Config.GUILD_CHARTER.get())
        {
            return Verdict.VALID;
        }
        IBuilding owner = null;
        int best = mine;
        for (final IBuilding b : colony.getServerBuildingManager().getBuildings().values())
        {
            if (b.getPosition().equals(own.getPosition()) || b.getBuildingLevel() < 1)
            {
                continue;
            }
            for (final ICraftingBuildingModule m : RecipeOptions.craftingModules(b))
            {
                final int c = claim(m, recipe);
                if (c > best)
                {
                    best = c;
                    owner = b;
                }
            }
        }
        return owner == null ? new Verdict(true, null, mine, NO_CLAIM) : new Verdict(false, owner, mine, best);
    }

    /** The hut with a stronger claim to this recipe, or null. */
    @Nullable
    public static IBuilding tradeOwner(final IColony colony, final IBuilding own, final ICraftingBuildingModule module, final IGenericRecipe recipe)
    {
        return judge(colony, own, module, recipe).owner();
    }

    public static boolean mayLearn(final IColony colony, final IBuilding own, final ICraftingBuildingModule module, final IGenericRecipe recipe)
    {
        return judge(colony, own, module, recipe).valid();
    }
}
