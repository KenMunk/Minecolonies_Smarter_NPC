package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.SmarterNpc;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.minecolonies.api.crafting.IRecipeStorage;
import com.minecolonies.api.crafting.ItemStorage;
import com.minecolonies.api.crafting.RecipeStorage;
import com.minecolonies.api.crafting.registry.CraftingType;
import com.minecolonies.api.equipment.ModEquipmentTypes;
import com.minecolonies.api.equipment.registry.EquipmentTypeEntry;
import com.minecolonies.api.research.util.ResearchConstants;
import com.minecolonies.core.colony.crafting.RecipeAnalyzer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeManager;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the recipes a citizen could learn into its <b>own</b> work building for a given need, and the
 * recipe capacity of crafting buildings (for [Can Make] signs).
 */
public final class RecipeOptions
{
    private static final int MAX_OPTIONS_PER_MODULE = 6;

    private static RecipeManager cachedFor;
    private static Map<CraftingType, List<IGenericRecipe>> vanillaMap;

    private static Method getActiveRecipes;
    private static Method getMaxRecipes;
    private static boolean reflectionTried;

    private RecipeOptions()
    {
    }

    /** One learnable recipe in one crafting module of the citizen's own building. */
    public record Option(
        ICraftingBuildingModule module,
        IGenericRecipe recipe,
        IRecipeStorage storage,
        IToken<?> token,
        String name,
        double coverage,
        int distinctInputs,
        boolean needsTool,
        double freeSlotsAfter)
    {
    }

    /** Recipe capacity of a crafting module, as MineColonies computes it. */
    public record Capacity(int used, int max)
    {
        public boolean full()
        {
            return used >= max;
        }
    }

    public static List<ICraftingBuildingModule> craftingModules(final IBuilding building)
    {
        return building.getModules(ICraftingBuildingModule.class);
    }

    private static Map<CraftingType, List<IGenericRecipe>> vanillaRecipes(final ServerLevel level)
    {
        final RecipeManager rm = level.getRecipeManager();
        if (vanillaMap == null || cachedFor != rm)
        {
            vanillaMap = RecipeAnalyzer.buildVanillaRecipesMap(rm, level);
            cachedFor = rm;
        }
        return vanillaMap;
    }

    /**
     * Learnable recipes in {@code citizen}'s own building whose output fills {@code deliverable}.
     * Only modules of the citizen's work building are considered, never another building.
     */
    public static List<Option> learnOptions(final ServerLevel level, final ICitizenData citizen, final IBuilding building,
        final IDeliverable deliverable, final int count, final Stock stock)
    {
        final List<Option> out = new ArrayList<>();
        final Map<CraftingType, List<IGenericRecipe>> recipes = vanillaRecipes(level);
        for (final ICraftingBuildingModule module : craftingModules(building))
        {
            final List<IGenericRecipe> found;
            try
            {
                found = RecipeAnalyzer.findRecipes(recipes, module, level);
            }
            catch (final RuntimeException e)
            {
                SmarterNpc.LOGGER.debug("Recipe lookup failed for module {}", module.getUid(), e);
                continue;
            }
            final Capacity cap = capacity(module, building.getColony());
            int added = 0;
            for (final IGenericRecipe recipe : found)
            {
                if (added >= MAX_OPTIONS_PER_MODULE)
                {
                    break;
                }
                if (recipe.getRequiredEntity() != null || !producesFor(recipe, deliverable))
                {
                    continue;
                }
                if (!Charter.mayLearn(building.getColony(), building, module, recipe))
                {
                    SmarterNpc.LOGGER.debug("[smarternpc] {} may not learn {}: outside the hut's trade", building.getBuildingDisplayName(),
                        recipe.getPrimaryOutput().getHoverName().getString());
                    continue;
                }
                final IRecipeStorage storage = toStorage(recipe, citizen, building, stock);
                if (storage == null)
                {
                    continue;
                }
                final IToken<?> token = IColonyManager.getInstance().getRecipeManager().checkOrAddRecipe(storage);
                if (token == null || module.holdsRecipe(token) || !module.canRecipeBeAdded(token))
                {
                    continue;
                }
                final Set<Item> distinct = new HashSet<>();
                recipe.getInputs().forEach(alts -> alts.stream().filter(s -> !s.isEmpty()).findFirst().ifPresent(s -> distinct.add(s.getItem())));
                out.add(new Option(module, recipe, storage, token, recipe.getPrimaryOutput().getHoverName().getString(),
                    coverage(recipe, citizen, building, count, stock), distinct.size(), needsTool(recipe),
                    cap.max() <= 0 ? 0 : Math.max(0, (cap.max() - cap.used() - 1) / (double) cap.max())));
                added++;
            }
        }
        out.sort(Comparator.comparingDouble(Option::coverage).reversed());
        return out;
    }

    /**
     * Any known recipe (of any crafting type) that makes the item, regardless of who could learn it. Used for
     * LEAD notes when nothing fits the citizen's own building.
     */
    @javax.annotation.Nullable
    public static IGenericRecipe anyRecipeFor(final ServerLevel level, final IDeliverable deliverable)
    {
        for (final List<IGenericRecipe> list : vanillaRecipes(level).values())
        {
            for (final IGenericRecipe r : list)
            {
                if (r.getRequiredEntity() == null && producesFor(r, deliverable))
                {
                    return r;
                }
            }
        }
        return null;
    }

    /** Short human description: "6 Oak Planks (3x3 crafting)". */
    public static String describe(final IGenericRecipe recipe)
    {
        final Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (final List<ItemStack> alts : recipe.getInputs())
        {
            alts.stream().filter(s -> !s.isEmpty()).findFirst()
                .ifPresent(s -> counts.merge(s.getHoverName().getString(), Math.max(1, s.getCount()), Integer::sum));
        }
        final StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (final Map.Entry<String, Integer> e : counts.entrySet())
        {
            if (shown == 3)
            {
                sb.append(", ...");
                break;
            }
            if (shown > 0)
            {
                sb.append(", ");
            }
            sb.append(e.getValue()).append(' ').append(e.getKey());
            shown++;
        }
        final String type;
        if (recipe.getIntermediate() == net.minecraft.world.level.block.Blocks.FURNACE)
        {
            type = "smelting";
        }
        else if (recipe.getGridSize() >= 3)
        {
            type = "3x3 crafting";
        }
        else if (recipe.getGridSize() == 2)
        {
            type = "2x2 crafting";
        }
        else if (recipe.getIntermediate() != null && recipe.getIntermediate() != net.minecraft.world.level.block.Blocks.AIR)
        {
            type = "at a " + recipe.getIntermediate().getName().getString();
        }
        else
        {
            type = "special crafting";
        }
        return sb + " (" + type + ")";
    }

    private static boolean producesFor(final IGenericRecipe recipe, final IDeliverable deliverable)
    {
        if (deliverable.matches(recipe.getPrimaryOutput()))
        {
            return true;
        }
        for (final ItemStack s : recipe.getAllMultiOutputs())
        {
            if (deliverable.matches(s))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean needsTool(final IGenericRecipe recipe)
    {
        final EquipmentTypeEntry tool = recipe.getRequiredTool();
        return tool != null && tool != ModEquipmentTypes.none.get();
    }

    /**
     * Builds the recipe exactly like MineColonies' own teaching GUI does: one entry per grid slot (empty
     * slots included), grid slots with count 1, the result, and leftover items such as empty buckets.
     */
    private static IRecipeStorage toStorage(final IGenericRecipe recipe, final ICitizenData citizen, final IBuilding building, final Stock stock)
    {
        final int grid = Math.max(1, recipe.getGridSize());
        final List<ItemStorage> inputs = new ArrayList<>();
        for (final List<ItemStack> alternatives : recipe.getInputs())
        {
            final ItemStack pick = bestAlternative(alternatives, citizen, building, stock);
            final ItemStack copy = pick.copy();
            if (grid > 1 && !copy.isEmpty())
            {
                copy.setCount(1);
            }
            inputs.add(new ItemStorage(copy));
        }
        if (inputs.stream().allMatch(s -> s.getItemStack().isEmpty()))
        {
            return null;
        }
        if (grid > 1)
        {
            while (inputs.size() < grid * grid)
            {
                inputs.add(new ItemStorage(ItemStack.EMPTY));
            }
        }
        final RecipeStorage.Builder b = RecipeStorage.builder()
            .withInputs(inputs)
            .withPrimaryOutput(recipe.getPrimaryOutput().copy())
            .withSecondaryOutputs(recipe.getAdditionalOutputs())
            .withGridSize(grid)
            .withIntermediate(recipe.getIntermediate());
        if (recipe.getRequiredTool() != null)
        {
            b.withRequiredTool(recipe.getRequiredTool());
        }
        if (recipe.getLootTable() != null)
        {
            b.withLootTable(recipe.getLootTable());
        }
        return b.build();
    }

    /** Among a slot's acceptable items, the one the colony has the most of. */
    private static ItemStack bestAlternative(final List<ItemStack> alternatives, final ICitizenData citizen, final IBuilding building, final Stock stock)
    {
        ItemStack best = ItemStack.EMPTY;
        int bestCount = -1;
        for (final ItemStack s : alternatives)
        {
            if (s.isEmpty())
            {
                continue;
            }
            final int c = stock.reachable(citizen, building, s.getItem());
            if (c > bestCount)
            {
                best = s;
                bestCount = c;
            }
        }
        return best;
    }

    /** Average share of each ingredient that is reachable for the whole requested amount (0..1). */
    private static double coverage(final IGenericRecipe recipe, final ICitizenData citizen, final IBuilding building, final int count, final Stock stock)
    {
        final int perCraft = Math.max(1, recipe.getPrimaryOutput().getCount());
        final int crafts = (int) Math.ceil(Math.max(1, count) / (double) perCraft);
        // group identical slots so "3 planks" counts as one ingredient needing 3 per craft
        final Map<Item, Integer> perCraftNeed = new java.util.HashMap<>();
        final Map<Item, List<ItemStack>> altsFor = new java.util.HashMap<>();
        for (final List<ItemStack> alts : recipe.getInputs())
        {
            final ItemStack first = alts.stream().filter(s -> !s.isEmpty()).findFirst().orElse(ItemStack.EMPTY);
            if (first.isEmpty())
            {
                continue;
            }
            perCraftNeed.merge(first.getItem(), Math.max(1, first.getCount()), Integer::sum);
            altsFor.putIfAbsent(first.getItem(), alts);
        }
        if (perCraftNeed.isEmpty())
        {
            return 1.0;
        }
        double sum = 0;
        for (final Map.Entry<Item, Integer> e : perCraftNeed.entrySet())
        {
            int available = 0;
            for (final ItemStack alt : altsFor.get(e.getKey()))
            {
                if (!alt.isEmpty())
                {
                    available = Math.max(available, stock.reachable(citizen, building, alt.getItem()));
                }
            }
            sum += Math.min(1.0, available / (double) (e.getValue() * crafts));
        }
        return sum / perCraftNeed.size();
    }

    // ---- capacity (for [Can Make] signs) ----

    /**
     * MineColonies' recipe capacity. The exact numbers live in non-public methods
     * ({@code getActiveRecipes}, {@code getMaxRecipes}); if reflection fails we fall back to the same formula
     * computed from public API.
     */
    public static Capacity capacity(final ICraftingBuildingModule module, final IColony colony)
    {
        initReflection(module);
        Integer used = null;
        Integer max = null;
        try
        {
            if (getActiveRecipes != null && getActiveRecipes.getDeclaringClass().isInstance(module))
            {
                used = (Integer) getActiveRecipes.invoke(module);
            }
            if (getMaxRecipes != null && getMaxRecipes.getDeclaringClass().isInstance(module))
            {
                max = (Integer) getMaxRecipes.invoke(module);
            }
        }
        catch (final ReflectiveOperationException | RuntimeException ignored)
        {
            // fall through to the public-API estimate
        }
        if (used == null)
        {
            final List<IToken<?>> recipes = module.getRecipes();
            int active = 0;
            for (final IToken<?> t : recipes)
            {
                if (!module.isDisabled(t))
                {
                    active++;
                }
            }
            used = active;
        }
        if (max == null)
        {
            final double research = colony.getResearchManager().getResearchEffects().getEffectStrength(ResearchConstants.RECIPES);
            final double many = module.canLearnManyRecipes() ? 5.0 : 1.0;
            max = (int) (Math.pow(2.0, module.getBuilding().getBuildingLevel()) * (1.0 + research) * many);
        }
        return new Capacity(used, max);
    }

    private static void initReflection(final ICraftingBuildingModule sample)
    {
        if (reflectionTried)
        {
            return;
        }
        reflectionTried = true;
        try
        {
            final Class<?> c = Class.forName("com.minecolonies.core.colony.buildings.modules.AbstractCraftingBuildingModule");
            getActiveRecipes = c.getDeclaredMethod("getActiveRecipes");
            getActiveRecipes.setAccessible(true);
            getMaxRecipes = c.getDeclaredMethod("getMaxRecipes");
            getMaxRecipes.setAccessible(true);
        }
        catch (final ReflectiveOperationException | RuntimeException e)
        {
            SmarterNpc.LOGGER.warn("Could not read MineColonies recipe counts by reflection; using the formula instead", e);
            getActiveRecipes = null;
            getMaxRecipes = null;
        }
    }

    /** Names of the recipes a module holds, for the right-click / study view. */
    public static List<String> recipeNames(final ICraftingBuildingModule module)
    {
        final List<String> names = new ArrayList<>();
        for (final IToken<?> t : module.getRecipes())
        {
            final IRecipeStorage s = IColonyManager.getInstance().getRecipeManager().getRecipe(t);
            if (s != null)
            {
                names.add(s.getPrimaryOutput().getHoverName().getString() + (module.isDisabled(t) ? " (off)" : ""));
            }
        }
        return names;
    }
}
