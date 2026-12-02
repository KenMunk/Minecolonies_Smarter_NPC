package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.data.Citation;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.kenmunk.smarternpc.data.Goodwill;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.requestable.crafting.AbstractCrafting;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.crafting.GenericRecipe;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.minecolonies.api.crafting.IRecipeStorage;
import com.minecolonies.core.colony.jobs.AbstractJobCrafter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Colonists judge the recipes their hut holds: does the hut really need it, is it something they like having
 * around, or was it an accident?
 * <ul>
 *     <li><b>Needed</b>: someone in the colony is asking for the product right now, the hut made it in the last
 *     three days (crafting tasks are watched as they happen), or the need it was learned for is still open.</li>
 *     <li><b>Liked</b>: not needed now, but the worker is fond of it. Its own trade (by {@link Charter} claim),
 *     a conservative streak ("might need it"), curiosity, having used it before, and feeling appreciated all count.</li>
 *     <li><b>Accident</b>: never used, nobody wants it, and the worker isn't fond of it.</li>
 *     <li><b>New</b>: less than a day old, too early to tell.</li>
 * </ul>
 * A recipe the colonist learned itself and now judges an accident is dropped once the hut is half full or the
 * recipe is three days old. The decision is penalized (SELF feedback) and the drop is written down. A recipe the
 * colonist learned that turns out to be needed is rewarded. Recipes the player taught are never touched; the
 * worker only mentions now and then that it never uses one.
 */
public final class RecipeReview
{
    public enum Value
    {
        NEEDED, LIKED, ACCIDENT, NEW
    }

    public record Assessment(String name, Value value, String reason, boolean colonistLearned, double fondness)
    {
    }

    private static final long DAY = 24000;
    private static final long REVIEW_EVERY = 6000;
    private static final long MENTION_EVERY = 3 * DAY;

    private final SmartNpcRuntime rt;
    private final Map<String, Long> lastReview = new HashMap<>();
    private final Map<String, Long> lastMention = new HashMap<>();
    /** recipe key + request id: crafting tasks already counted */
    private final Set<String> seenTasks = new HashSet<>();

    RecipeReview(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    // ---- watching the huts work ----

    /** Counts crafting tasks in each crafter's queue against the recipe they use. */
    public void observe(final IColony colony, final long now)
    {
        final IRequestManager rm = colony.getRequestManager();
        if (rm == null)
        {
            return;
        }
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            final IBuilding b = c.getWorkBuilding();
            if (b == null || !(c.getJob() instanceof AbstractJobCrafter<?, ?> job))
            {
                continue;
            }
            final List<IToken<?>> tasks = new ArrayList<>(job.getTaskQueue());
            if (job.getCurrentTask() != null)
            {
                tasks.add(job.getCurrentTask().getId());
            }
            for (final IToken<?> t : tasks)
            {
                final IRequest<?> r;
                try
                {
                    r = rm.getRequestForToken(t);
                }
                catch (final RuntimeException e)
                {
                    continue;
                }
                if (r == null || !(r.getRequest() instanceof AbstractCrafting crafting) || crafting.getRecipeID() == null)
                {
                    continue;
                }
                final UUID recipe = DecisionService.tokenUuid(crafting.getRecipeID());
                if (recipe == null)
                {
                    continue;
                }
                final String key = Citation.key(colony.getID(), b.getPosition(), recipe);
                if (seenTasks.add(key + "|" + t.getIdentifier()))
                {
                    final long[] u = use(key, now);
                    u[0] = now;
                    u[1]++;
                    rt.data().setDirty();
                }
            }
        }
    }

    private long[] use(final String key, final long firstSeen)
    {
        return rt.data().recipeUse.computeIfAbsent(key, k -> new long[] {-1, 0, firstSeen});
    }

    // ---- judging ----

    /** Each crafting hut's worker reviews the hut's recipes now and then, and acts on what it finds. */
    public void reviewAll(final IColony colony, final ServerLevel level)
    {
        final long now = level.getGameTime();
        List<IDeliverable> demand = null;
        for (final IBuilding b : List.copyOf(colony.getServerBuildingManager().getBuildings().values()))
        {
            if (RecipeOptions.craftingModules(b).isEmpty())
            {
                continue;
            }
            final String bKey = colony.getID() + "|" + b.getPosition().asLong();
            if (now - lastReview.getOrDefault(bKey, Long.MIN_VALUE / 2) < REVIEW_EVERY)
            {
                continue;
            }
            lastReview.put(bKey, now);
            if (demand == null)
            {
                demand = demand(colony);
            }
            final List<Assessment> found = review(level, colony, b, demand, now, true);
            if (!found.isEmpty())
            {
                SmarterNpc.LOGGER.debug("[smarternpc] Recipe review at {}: {}", b.getBuildingDisplayName(), found);
            }
        }
    }

    /** Judges a hut's recipes without acting on them (for commands and sign details). */
    public List<Assessment> assess(final IColony colony, final IBuilding b, final long now)
    {
        return review(null, colony, b, demand(colony), now, false);
    }

    private List<Assessment> review(@Nullable final ServerLevel level, final IColony colony, final IBuilding b, final List<IDeliverable> demand,
        final long now, final boolean act)
    {
        final List<Assessment> out = new ArrayList<>();
        final ICitizenData worker = b.getAllAssignedCitizen().stream().findFirst().orElse(null);
        if (worker == null)
        {
            return out;
        }
        final Personality p = rt.personality(worker);
        final Goodwill gw = rt.data().goodwill.get(SmartNpcData.citizenKey(colony.getID(), worker.getId()));
        final double appreciated = gw == null ? 0 : gw.value;

        for (final ICraftingBuildingModule module : RecipeOptions.craftingModules(b))
        {
            final RecipeOptions.Capacity cap = RecipeOptions.capacity(module, colony);
            for (final IToken<?> token : List.copyOf(module.getRecipes()))
            {
                final UUID id = DecisionService.tokenUuid(token);
                final IRecipeStorage storage = IColonyManager.getInstance().getRecipeManager().getRecipe(token);
                if (id == null || storage == null)
                {
                    continue;
                }
                final ItemStack output = storage.getPrimaryOutput();
                final String name = output.getHoverName().getString();
                final DecisionRecord d = learnedBy(colony.getID(), id);
                final boolean colonistLearned = d != null || learnedRecord(colony.getID(), id) != null;
                final long[] u = use(Citation.key(colony.getID(), b.getPosition(), id), d != null ? d.openedTick : now);
                final long age = now - u[2];
                final long uses = u[1];

                final boolean wanted = demand.stream().anyMatch(dl -> dl.matches(output));
                final boolean recent = uses > 0 && now - u[0] < 3 * DAY;
                final NeedRecord need = d == null ? null : rt.data().needs.get(d.needId);
                final boolean forOpenNeed = need != null && need.isActive();

                int claim = Charter.GENERAL;
                try
                {
                    final IGenericRecipe g = GenericRecipe.of(token);
                    if (g != null)
                    {
                        claim = Charter.claim(module, g);
                    }
                }
                catch (final RuntimeException ignored)
                {
                    // keep the default
                }
                final double fondness = 0.35 * p.conservatism() + 0.25 * p.curiosity()
                    + (claim >= Charter.CHARTERED ? 0.35 : claim == Charter.SPECIALIST ? 0.2 : 0.0)
                    + (uses > 0 ? 0.15 : 0.0) + 0.1 * appreciated;

                final Value value;
                final String reason;
                if (wanted || recent || forOpenNeed)
                {
                    value = Value.NEEDED;
                    reason = wanted ? "someone is asking for it" : forOpenNeed ? "learned for an open need"
                        : "made it " + ((now - u[0]) / 1200) + " min ago (" + uses + "x)";
                }
                else if (age < DAY)
                {
                    value = Value.NEW;
                    reason = "too new to tell";
                }
                else if (fondness >= 0.5 || uses > 0)
                {
                    value = Value.LIKED;
                    reason = claim >= Charter.SPECIALIST ? "it's my trade" : uses > 0 ? "used to need it" : "nice to have around";
                }
                else
                {
                    value = Value.ACCIDENT;
                    reason = "never used in " + (age / DAY) + " day(s), nobody asks for it";
                }
                out.add(new Assessment(name, value, reason, colonistLearned, fondness));

                if (act && level != null)
                {
                    act(level, worker, module, token, cap, d, colonistLearned, value, name, age, now);
                }
            }
        }
        return out;
    }

    private void act(final ServerLevel level, final ICitizenData worker, final ICraftingBuildingModule module, final IToken<?> token,
        final RecipeOptions.Capacity cap, @Nullable final DecisionRecord d, final boolean colonistLearned, final Value value, final String name,
        final long age, final long now)
    {
        if (d != null && value == Value.NEEDED && !d.selfRated)
        {
            d.selfRated = true;
            if (rt.data().brain.ledger().isOpen(d.id))
            {
                rt.data().brain.ledger().addFeedback(d.id, FeedbackSource.SELF, 0.4);
            }
            rt.data().setDirty();
            SmarterNpc.LOGGER.info("[smarternpc] {} finds {} worth learning (decision #{})", worker.getName(), name, d.id);
            return;
        }
        if (value != Value.ACCIDENT)
        {
            return;
        }
        if (colonistLearned)
        {
            final boolean pressed = cap.max() > 0 && cap.used() * 2 >= cap.max();
            if (pressed || age >= 3 * DAY)
            {
                module.removeRecipe(token);
                CitizenChat.say(level, worker, CitizenChat.line(rt.personality(worker), "drop", name));
                final UUID id = DecisionService.tokenUuid(token);
                if (d != null)
                {
                    DecisionService.dropAccident(rt, level, d, "never needed it");
                }
                else
                {
                    rt.data().learned.values().forEach(list -> list.removeIf(lr -> lr.recipeId().equals(id)));
                    rt.data().setDirty();
                }
                SmarterNpc.LOGGER.info("[smarternpc] {} dropped {}: an accident, never used", worker.getName(), name);
            }
            return;
        }
        // player-taught: say so now and then, never touch it
        final String key = worker.getColony().getID() + "|" + worker.getId() + "|" + token.getIdentifier();
        if (now - lastMention.getOrDefault(key, Long.MIN_VALUE / 2) >= MENTION_EVERY)
        {
            lastMention.put(key, now);
            CitizenChat.say(level, worker, CitizenChat.line(rt.personality(worker), "unused", name));
        }
    }

    /** What colonists are asking for right now: every open request of every building. */
    private static List<IDeliverable> demand(final IColony colony)
    {
        final List<IDeliverable> out = new ArrayList<>();
        for (final IBuilding b : colony.getServerBuildingManager().getBuildings().values())
        {
            final List<Integer> ids = new ArrayList<>();
            ids.add(-1);
            b.getAllAssignedCitizen().forEach(c -> ids.add(c.getId()));
            for (final int id : ids)
            {
                try
                {
                    for (final IRequest<?> r : b.getOpenRequests(id))
                    {
                        if (r.getRequest() instanceof IDeliverable dl)
                        {
                            out.add(dl);
                        }
                    }
                }
                catch (final RuntimeException ignored)
                {
                    // a building without request data
                }
            }
        }
        return out;
    }

    @Nullable
    private DecisionRecord learnedBy(final int colonyId, final UUID recipeId)
    {
        for (final DecisionRecord d : rt.data().decisions.values())
        {
            if (d.learn && !d.undone && d.colonyId == colonyId && recipeId.equals(d.recipeId))
            {
                return d;
            }
        }
        return null;
    }

    @Nullable
    private com.kenmunk.smarternpc.data.LearnedRecipe learnedRecord(final int colonyId, final UUID recipeId)
    {
        for (final Map.Entry<String, List<com.kenmunk.smarternpc.data.LearnedRecipe>> e : rt.data().learned.entrySet())
        {
            if (e.getKey().startsWith(colonyId + ":"))
            {
                for (final com.kenmunk.smarternpc.data.LearnedRecipe lr : e.getValue())
                {
                    if (lr.recipeId().equals(recipeId))
                    {
                        return lr;
                    }
                }
            }
        }
        return null;
    }

    public void clear()
    {
        lastReview.clear();
        lastMention.clear();
        seenTasks.clear();
    }
}
