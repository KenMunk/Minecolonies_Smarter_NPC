package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.board.SignTexts;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.Citation;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.IGuardBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.crafting.GenericRecipe;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Guards as the town watch, checking that every hut only sells what it is licensed for (see {@link Charter}).
 * <p>
 * On their rounds, guards inspect the recipes stored in every crafting hut within range. A recipe that is outside the
 * hut's trade, or competes with a hut that has a stronger claim, gets a <b>citation</b>: the guard demands it be taken
 * down.
 * <ul>
 *     <li>A recipe a colonist learned on its own: the hut's worker complies at once. The learning decision is
 *     penalized (NPC feedback) and written down, and its need goes back on the board.</li>
 *     <li>A recipe the player taught: the guard posts a [Notice] on the Need Board and gives the player until the
 *     deadline to take it down or grant the hut a license. After that the guard suspends it (switches it off in
 *     the hut), or removes it if {@code guardsRevokePlayerRecipes} is set.</li>
 * </ul>
 */
public final class Enforcement
{
    private static final long REINSPECT_TICKS = 24000;
    private final SmartNpcRuntime rt;
    /** citation key -> tick last inspected */
    private final Map<String, Long> inspected = new HashMap<>();

    Enforcement(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    // ---- rounds ----

    public void patrol(final IColony colony, final ServerLevel level)
    {
        final long now = level.getGameTime();
        final List<ICitizenData> guards = guards(colony);
        followUp(colony, level, guards, now);

        final int range = Config.GUARD_INSPECT_RANGE.get();
        if (range <= 0 || guards.isEmpty())
        {
            return;
        }
        for (final IBuilding b : List.copyOf(colony.getServerBuildingManager().getBuildings().values()))
        {
            final List<ICraftingBuildingModule> modules = RecipeOptions.craftingModules(b);
            if (modules.isEmpty())
            {
                continue;
            }
            final ICitizenData guard = nearest(guards, b, range);
            if (guard == null)
            {
                continue;
            }
            for (final ICraftingBuildingModule module : modules)
            {
                for (final IToken<?> token : List.copyOf(module.getRecipes()))
                {
                    inspect(level, colony, guard, b, module, token, now);
                }
            }
        }
    }

    private void inspect(final ServerLevel level, final IColony colony, final ICitizenData guard, final IBuilding hut,
        final ICraftingBuildingModule module, final IToken<?> token, final long now)
    {
        final UUID recipeId = DecisionService.tokenUuid(token);
        if (recipeId == null || module.isDisabled(token))
        {
            return; // a switched-off recipe is not being sold
        }
        final String key = Citation.key(colony.getID(), hut.getPosition(), recipeId);
        if (rt.data().licenses.contains(key) || openCitation(key) != null
            || now - inspected.getOrDefault(key, Long.MIN_VALUE / 2) < REINSPECT_TICKS)
        {
            return;
        }
        inspected.put(key, now);
        final IGenericRecipe recipe;
        try
        {
            recipe = GenericRecipe.of(token);
        }
        catch (final RuntimeException e)
        {
            return;
        }
        if (recipe == null)
        {
            return;
        }
        final Charter.Verdict verdict = Charter.judge(colony, hut, module, recipe);
        if (verdict.valid())
        {
            return;
        }
        cite(level, colony, guard, hut, module, token, recipeId, recipe, verdict, now);
    }

    private void cite(final ServerLevel level, final IColony colony, final ICitizenData guard, final IBuilding hut,
        final ICraftingBuildingModule module, final IToken<?> token, final UUID recipeId, final IGenericRecipe recipe,
        final Charter.Verdict verdict, final long now)
    {
        final DecisionRecord learnedBy = learnedBy(colony.getID(), recipeId);
        final String item = recipe.getPrimaryOutput().getHoverName().getString();
        final Citation c = new Citation(rt.data().nextCitationId++, colony.getID(), hut.getPosition(), recipeId, item,
            hut.getBuildingDisplayName(), verdict.owner() == null ? "" : verdict.owner().getBuildingDisplayName(), guard.getName(),
            learnedBy == null, now, now + Config.CITATION_GRACE_TICKS.get());
        rt.data().citations.put(c.id, c);
        rt.data().setDirty();

        final Component hutName = Component.translatable(hut.getBuildingDisplayName());
        CitizenChat.say(level, guard, CitizenChat.line(rt.personality(guard), "demand", hutName, item, verdict.reason()));
        SmarterNpc.LOGGER.info("[smarternpc] Citation #{}: guard {} demands the {} take down {} ({}; claim {} vs {})", c.id, guard.getName(),
            hutName.getString(), item, verdict.reason().getString(), verdict.claim(), verdict.ownerClaim());

        if (learnedBy != null)
        {
            // the colonist's own choice: the worker complies on the spot
            module.removeRecipe(token);
            final ICitizenData worker = colony.getCitizenManager().getCivilian(learnedBy.citizenId);
            if (worker != null)
            {
                CitizenChat.say(level, worker, CitizenChat.line(rt.personality(worker), "comply", item));
            }
            DecisionService.revoke(rt, level, learnedBy, guard.getName(), verdict.reason().getString());
            close(level, c, Citation.State.COMPLIED, now);
            return;
        }
        // player-taught: public notice and a deadline
        for (final ServerPlayer p : level.players())
        {
            if (colony.getPermissions().isColonyMember(p))
            {
                p.sendSystemMessage(describe(c, now));
                p.sendSystemMessage(buttons(c));
            }
        }
        postNotice(level, c, now);
    }

    /** Checks open citations: taken down, licensed, or past the deadline. */
    private void followUp(final IColony colony, final ServerLevel level, final List<ICitizenData> guards, final long now)
    {
        for (final Citation c : List.copyOf(rt.data().citations.values()))
        {
            if (c.colonyId != colony.getID() || !c.state.open())
            {
                continue;
            }
            final Held held = find(colony, c);
            if (held == null || held.module.isDisabled(held.token))
            {
                close(level, c, Citation.State.COMPLIED, now);
                continue;
            }
            if (rt.data().licenses.contains(c.key()))
            {
                close(level, c, Citation.State.LICENSED, now);
                continue;
            }
            if (now < c.deadlineTick || guards.isEmpty())
            {
                continue;
            }
            final ICitizenData guard = guards.get(0);
            final Component hutName = Component.translatable(c.hutKey);
            if (Config.GUARDS_REVOKE_PLAYER_RECIPES.get())
            {
                held.module.removeRecipe(held.token);
                CitizenChat.say(level, guard, CitizenChat.line(rt.personality(guard), "revoke", hutName, c.itemName));
                close(level, c, Citation.State.REVOKED, now);
            }
            else
            {
                held.module.toggle(held.index);
                CitizenChat.say(level, guard, CitizenChat.line(rt.personality(guard), "suspend", hutName, c.itemName));
                close(level, c, Citation.State.SUSPENDED, now);
            }
            SmarterNpc.LOGGER.info("[smarternpc] Citation #{} deadline passed: {} {} in the {}", c.id, c.state, c.itemName, hutName.getString());
        }
    }

    // ---- player actions ----

    /** The player takes the recipe down now. */
    public Component takeDown(final ServerLevel level, final ServerPlayer player, final int citationId)
    {
        final Citation c = rt.data().citations.get(citationId);
        final IColony colony = c == null ? null : IColonyManager.getInstance().getColonyByWorld(c.colonyId, level);
        if (colony == null || !c.state.open())
        {
            return Component.literal("No open citation #" + citationId + ".").withStyle(ChatFormatting.YELLOW);
        }
        if (!mayManage(colony, player))
        {
            return Component.literal("Only colony officers can answer citations.").withStyle(ChatFormatting.RED);
        }
        final Held held = find(colony, c);
        if (held != null)
        {
            held.module.removeRecipe(held.token);
        }
        close(level, c, Citation.State.COMPLIED, level.getGameTime());
        return Component.literal("Took down " + c.itemName + " from the " + Component.translatable(c.hutKey).getString()
            + ". Citation #" + c.id + " closed.").withStyle(ChatFormatting.GREEN);
    }

    /** The player licenses the hut for this recipe: guards leave it alone from now on. */
    public Component license(final ServerLevel level, final ServerPlayer player, final int citationId)
    {
        final Citation c = rt.data().citations.get(citationId);
        final IColony colony = c == null ? null : IColonyManager.getInstance().getColonyByWorld(c.colonyId, level);
        if (colony == null)
        {
            return Component.literal("No citation #" + citationId + ".").withStyle(ChatFormatting.YELLOW);
        }
        if (!mayManage(colony, player))
        {
            return Component.literal("Only colony officers can grant licenses.").withStyle(ChatFormatting.RED);
        }
        rt.data().licenses.add(c.key());
        final Held held = find(colony, c);
        if (held != null && held.module.isDisabled(held.token))
        {
            held.module.toggle(held.index); // a suspended recipe is switched back on
        }
        close(level, c, Citation.State.LICENSED, level.getGameTime());
        return Component.literal("The " + Component.translatable(c.hutKey).getString() + " is now licensed to make " + c.itemName + ".")
            .withStyle(ChatFormatting.GREEN);
    }

    private static boolean mayManage(final IColony colony, final ServerPlayer player)
    {
        return player.hasPermissions(2) || colony.getPermissions().hasPermission(player, com.minecolonies.api.colony.permissions.Action.MANAGE_HUTS);
    }

    // ---- text ----

    public static Component describe(final Citation c, final long now)
    {
        final MutableComponent m = Component.literal("[Notice #" + c.id + "] ").withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD)
            .append(Component.literal("Guard " + c.guardName + ": the ").withStyle(ChatFormatting.WHITE))
            .append(Component.translatable(c.hutKey).withStyle(ChatFormatting.WHITE))
            .append(Component.literal(" must take down " + c.itemName + " (").withStyle(ChatFormatting.WHITE))
            .append(c.ownerKey.isEmpty() ? Component.translatable("smarternpc.charter.offtrade")
                : Component.translatable("smarternpc.charter.competes", Component.translatable(c.ownerKey)))
            .append(Component.literal("). ").withStyle(ChatFormatting.WHITE));
        if (c.state.open())
        {
            final long left = Math.max(0, c.deadlineTick - now);
            m.append(Component.literal("Deadline in " + (left / 1200) + " min.").withStyle(ChatFormatting.GRAY));
        }
        else
        {
            m.append(Component.literal(c.state.name().toLowerCase()).withStyle(ChatFormatting.GRAY));
        }
        return m;
    }

    public static MutableComponent buttons(final Citation c)
    {
        return Component.literal("  ")
            .append(button("Take down", ChatFormatting.GOLD, "/smartnpc citation " + c.id + " takedown", "Remove the recipe from the hut now"))
            .append(Component.literal(" "))
            .append(button("Grant license", ChatFormatting.GREEN, "/smartnpc citation " + c.id + " license",
                "Let this hut keep making it; guards won't cite it again"));
    }

    private static MutableComponent button(final String label, final ChatFormatting color, final String command, final String hover)
    {
        return Component.literal("[" + label + "]").withStyle(s -> s.withColor(color).withBold(true)
            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    // ---- helpers ----

    private void postNotice(final ServerLevel level, final Citation c, final long now)
    {
        final BoardRecord board = BoardService.nearestBoard(rt.data(), c.colonyId, BoardService.dim(level), c.building);
        if (board != null)
        {
            BoardService.postNotice(level, board, c, SignTexts.notice(c.hutKey, c.itemName, "by day " + (c.deadlineTick / 24000 + 1)), rt.data());
        }
    }

    private void close(final ServerLevel level, final Citation c, final Citation.State state, final long now)
    {
        c.state = state;
        c.closedTick = now;
        if (c.signPos != null)
        {
            BoardService.clearSlot(level, rt.data(), c.signPos);
        }
        rt.data().setDirty();
    }

    @Nullable
    private Citation openCitation(final String key)
    {
        for (final Citation c : rt.data().citations.values())
        {
            if (c.state.open() && c.key().equals(key))
            {
                return c;
            }
        }
        return null;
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

    private record Held(ICraftingBuildingModule module, IToken<?> token, int index)
    {
    }

    @Nullable
    private static Held find(final IColony colony, final Citation c)
    {
        final IBuilding b = colony.getServerBuildingManager().getBuilding(c.building);
        if (b == null)
        {
            return null;
        }
        for (final ICraftingBuildingModule m : RecipeOptions.craftingModules(b))
        {
            final List<IToken<?>> recipes = m.getRecipes();
            for (int i = 0; i < recipes.size(); i++)
            {
                if (c.recipeId.equals(DecisionService.tokenUuid(recipes.get(i))))
                {
                    return new Held(m, recipes.get(i), i);
                }
            }
        }
        return null;
    }

    private static List<ICitizenData> guards(final IColony colony)
    {
        final List<ICitizenData> out = new ArrayList<>();
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            if (c.getWorkBuilding() instanceof IGuardBuilding && c.getEntity().isPresent())
            {
                out.add(c);
            }
        }
        return out;
    }

    @Nullable
    private static ICitizenData nearest(final List<ICitizenData> guards, final IBuilding b, final int range)
    {
        ICitizenData best = null;
        double bestD = (double) range * range;
        for (final ICitizenData g : guards)
        {
            final Optional<AbstractEntityCitizen> e = g.getEntity();
            if (e.isPresent())
            {
                final double d = e.get().blockPosition().distSqr(b.getPosition());
                if (d <= bestD)
                {
                    bestD = d;
                    best = g;
                }
            }
        }
        return best;
    }

    public void clear()
    {
        inspected.clear();
    }
}
