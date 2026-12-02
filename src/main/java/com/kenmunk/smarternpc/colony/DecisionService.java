package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.brain.Candidate;
import com.kenmunk.smarternpc.brain.CandidateScorer;
import com.kenmunk.smarternpc.brain.CraftFeatures;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.kenmunk.smarternpc.data.LearnedRecipe;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.NoteRecord;
import com.kenmunk.smarternpc.notes.NoteService;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Runs the craft-or-acquire decision for one citizen and one need, commits it, and turns feedback
 * (crafting results, player clicks, other colonists) into rewards for the brain.
 */
public final class DecisionService
{
    private DecisionService()
    {
    }

    /** A LEARN option or DEFER (option == null). */
    private record Choice(RecipeOptions.Option option)
    {
        boolean learn()
        {
            return option != null;
        }
    }

    /**
     * Decides for {@code citizen} whether to learn a recipe for {@code need} into its <b>own</b> work building or
     * leave it to the request system (DEFER).
     *
     * @param helper true if the need came from another building
     */
    public static void decide(final SmartNpcRuntime rt, final IColony colony, final ServerLevel level, final NeedRecord need,
        final IDeliverable deliverable, final ICitizenData citizen, final boolean helper, final Stock stock)
    {
        final IBuilding building = citizen.getWorkBuilding();
        if (building == null || RecipeOptions.craftingModules(building).isEmpty())
        {
            return;
        }
        final SmartNpcData data = rt.data();
        final long now = level.getGameTime();

        final List<RecipeOptions.Option> options = RecipeOptions.learnOptions(level, citizen, building, deliverable, need.count, stock);
        if (options.isEmpty())
        {
            log("{} ({}) can't learn anything in their own building for need #{} ({})",
                citizen.getName(), building.getBuildingDisplayName(), need.id, need.itemName);
            writeLead(rt, colony, level, need, deliverable, citizen, building, now);
            return;
        }

        final Personality p = rt.personality(citizen);
        final double bestCoverage = options.stream().mapToDouble(RecipeOptions.Option::coverage).max().orElse(0);
        final int warehouseHas = stockOfNeed(deliverable, options, stock);
        final double warehouseShare = Math.min(1.0, warehouseHas / (double) Math.max(1, need.count));
        final int sameItemNeeds = (int) data.needs.values().stream()
            .filter(n -> n.isActive() && n.colonyId == need.colonyId && n.itemName.equals(need.itemName)).count();
        final double ageMinutes = (now - need.createdTick) / 1200.0;
        final boolean own = !helper;
        final NoteService.Evidence needEvidence = rt.notes().evidence(citizen, need.itemId);

        final List<Candidate<Choice>> candidates = new ArrayList<>();
        for (final RecipeOptions.Option o : options)
        {
            final NoteService.Evidence ev = rt.notes().evidence(citizen, NoteService.itemId(o.recipe().getPrimaryOutput()));
            final CraftFeatures.Facts f = new CraftFeatures.Facts(true, p, o.coverage(), o.freeSlotsAfter(),
                building.getBuildingLevel(), own, ageMinutes, warehouseShare, need.count, o.distinctInputs(), o.needsTool(), sameItemNeeds,
                ev.outcome(), ev.count());
            candidates.add(new Candidate<>(CraftFeatures.encode(f), CraftFeatures.heuristic(f), new Choice(o)));
        }
        final CraftFeatures.Facts deferFacts = new CraftFeatures.Facts(false, p, bestCoverage, 1.0,
            building.getBuildingLevel(), own, ageMinutes, warehouseShare, need.count, 0, false, sameItemNeeds,
            needEvidence.outcome(), needEvidence.count());
        candidates.add(new Candidate<>(CraftFeatures.encode(deferFacts), CraftFeatures.heuristic(deferFacts), new Choice(null)));

        final CandidateScorer.Selection<Choice> sel = data.brain.select(candidates, p.temperature());
        logSelection(citizen, need, candidates, sel);

        final Choice choice = sel.chosen().payload();
        Consultation.Result vote = null;
        if (choice.learn())
        {
            // the colonists this affects weigh in from their own needs before anything is committed
            vote = Consultation.consult(rt, level, colony, citizen, need, choice.option(), stock);
            if (vote.rejected())
            {
                final long rid = data.brain.ledger().open(sel.chosen(), sel.chosenProbability(), now, Config.DECISION_TIMEOUT_TICKS.get());
                data.brain.ledger().addFeedback(rid, FeedbackSource.NPC, Math.max(-1.5, vote.score()));
                data.brain.closeAndLearn(rid);
                data.setDirty();
                CitizenChat.say(level, citizen, CitizenChat.line(p, "yield", choice.option().name()));
                log("{} backs down from learning {}: {} for, {} against", citizen.getName(), choice.option().name(),
                    vote.approvals(), vote.objections());
                return;
            }
        }
        if (choice.learn() && !data.tryConsumeLearnBudget(colony.getID(), now / 24000L, Config.MAX_LEARNED_PER_DAY.get()))
        {
            log("Daily learning limit reached for colony {}; {} defers", colony.getID(), citizen.getName());
            return;
        }

        final long id = data.brain.ledger().open(sel.chosen(), sel.chosenProbability(), now, Config.DECISION_TIMEOUT_TICKS.get());

        if (!choice.learn())
        {
            data.decisions.put(id, new DecisionRecord(id, colony.getID(), citizen.getId(), citizen.getName(), need.id, false, null,
                building.getPosition(), "", need.itemId, bestCoverage, helper, now));
            data.setDirty();
            return;
        }

        final RecipeOptions.Option o = choice.option();
        // addRecipe enforces MineColonies' recipe limit; on success MineColonies itself re-routes matching
        // requests from the player to this building (handleRecipeUpdate -> onColonyUpdate).
        if (!o.module().addRecipe(o.token()))
        {
            data.brain.ledger().close(id);
            log("addRecipe refused for {} in {}", o.name(), building.getBuildingDisplayName());
            return;
        }
        final UUID recipeId = tokenUuid(o.token());
        final String outputId = NoteService.itemId(o.recipe().getPrimaryOutput());
        final DecisionRecord learnedRecord = new DecisionRecord(id, colony.getID(), citizen.getId(), citizen.getName(), need.id, true, recipeId,
            building.getPosition(), o.name(), outputId, bestCoverage, helper, now);
        data.decisions.put(id, learnedRecord);
        if (vote != null && !vote.voters().isEmpty())
        {
            // the vote counts as the voters' rating: they don't rate it again when they hear about it
            learnedRecord.raters.addAll(vote.voters());
            learnedRecord.peerSum += vote.score();
            data.brain.ledger().addFeedback(id, FeedbackSource.NPC, Math.max(-1.5, Math.min(1.5, vote.score())));
        }
        final NoteRecord learnedNote = rt.notes().write(colony, citizen, NoteRecord.Kind.LEARNED, outputId, o.name(), need.id, 0,
            o.name() + " <- " + RecipeOptions.describe(o.recipe()) + " at my " + displayName(building) + ", "
                + Math.round(o.coverage() * 100) + "% of ingredients on hand. Need #" + need.id + ".", now);
        if (recipeId != null)
        {
            data.learnedBy(colony.getID(), citizen.getId()).add(new LearnedRecipe(recipeId, o.name(), building.getPosition(), now, id));
        }
        need.state = NeedRecord.State.LEARNING;
        need.stateTick = now;
        need.claimedBy = citizen.getName();
        BoardService.refreshNeedSign(level, need, now);
        data.setDirty();

        CitizenChat.say(level, citizen, CitizenChat.line(p, "claim", o.name(), Component.translatable(building.getBuildingDisplayName()))
            .append(CitizenChat.feedbackButtons(id, true)).append(CitizenChat.thanksButton(citizen)));
        // everyone within earshot now knows the need is being handled, and hears what was learned (and may rate it)
        for (final ICitizenData listener : CitizenChat.listeners(citizen, colony.getCitizenManager().getCitizens()))
        {
            rt.knowledge().learnNeed(colony.getID(), listener.getId(), need.id);
            rt.notes().hear(listener, learnedNote);
        }
    }

    private static int stockOfNeed(final IDeliverable deliverable, final List<RecipeOptions.Option> options, final Stock stock)
    {
        int best = 0;
        for (final RecipeOptions.Option o : options)
        {
            if (deliverable.matches(o.recipe().getPrimaryOutput()))
            {
                best = Math.max(best, stock.inWarehouse(o.recipe().getPrimaryOutput().getItem()));
            }
        }
        return best;
    }

    // ---- outcomes ----

    /**
     * The need finished. Rewards every open decision about it and closes them.
     *
     * @param filledByColony true if the colony (not the player) filled the request
     */
    public static void onNeedFinished(final SmartNpcRuntime rt, final IColony colony, final ServerLevel level, final NeedRecord need,
        final boolean done, final boolean filledByColony)
    {
        final SmartNpcData data = rt.data();
        final long now = level.getGameTime();
        for (final DecisionRecord d : data.decisions.values())
        {
            if (d.closed || d.outcomeKnown || d.needId != need.id || d.colonyId != need.colonyId)
            {
                continue;
            }
            d.outcomeKnown = true;
            final double hours = (now - d.openedTick) / 1000.0;
            double reward;
            if (d.learn)
            {
                if (!done)
                {
                    reward = -0.5;
                    resultNote(rt, level, d, -1, "FAILED: the request was cancelled.");
                }
                else if (filledByColony)
                {
                    reward = 1.0 * (1.0 - 0.5 * Math.min(1.0, hours / 24.0));
                    resultNote(rt, level, d, 1, String.format("OK: %d delivered to %s in %.1f days.", need.count, need.requesterName, hours / 24.0));
                    if (d.helper)
                    {
                        thankHelper(rt, colony, level, need, d);
                    }
                }
                else
                {
                    reward = -0.3; // learned, but the player still had to fill it
                    resultNote(rt, level, d, -1, "FAILED: the player had to bring them anyway.");
                }
            }
            else
            {
                if (!done)
                {
                    reward = 0.0;
                }
                else if (d.bestLearnCoverage >= 0.99)
                {
                    reward = -0.3; // everything was on hand: a missed chance to be self-sufficient
                }
                else if (filledByColony)
                {
                    reward = 0.5 * (1.0 - 0.5 * Math.min(1.0, hours / 24.0));
                }
                else
                {
                    reward = -0.1; // fell to the player
                }
            }
            data.brain.ledger().addFeedback(d.id, FeedbackSource.CRAFT_OUTCOME, reward);
            if (!d.learn)
            {
                close(rt, d);
            }
            // a LEARN stays open until its timeout: a review period in which peers' ratings, the player's thanks
            // and the learner's own judgement of the recipe (RecipeReview) still count
        }
    }

    /**
     * A LEARN decision whose need is still with the player a day later: the recipe didn't help. It is
     * penalized and the need goes back to [Need] so someone else can try.
     */
    public static void checkStaleLearns(final SmartNpcRuntime rt, final ServerLevel level, final NeedRecord need, final long now)
    {
        boolean stale = false;
        for (final DecisionRecord d : rt.data().decisions.values())
        {
            if (!d.closed && d.learn && d.needId == need.id && need.atPlayer && now - d.openedTick > 24000)
            {
                rt.data().brain.ledger().addFeedback(d.id, FeedbackSource.CRAFT_OUTCOME, -0.5);
                close(rt, d);
                resultNote(rt, level, d, -1, "FAILED: still waiting a day after learning (missing ingredients or tool?).");
                stale = true;
            }
        }
        if (stale && need.state == NeedRecord.State.LEARNING)
        {
            need.state = NeedRecord.State.OPEN;
            need.stateTick = now;
            need.claimedBy = "";
            BoardService.refreshNeedSign(level, need, now);
            rt.data().setDirty();
        }
    }

    /**
     * A guard cited a learned recipe for being outside the hut's trade, and the worker took it down. The learner is penalized (NPC
     * feedback), writes it down, and the need goes back on the board.
     */
    public static void revoke(final SmartNpcRuntime rt, final ServerLevel level, final DecisionRecord d, final String guard, final String reason)
    {
        d.undone = true;
        d.revoked = true;
        resultNote(rt, level, d, -1, "TAKEN DOWN on guard " + guard + "'s order: " + reason + ".");
        if (rt.data().brain.ledger().isOpen(d.id))
        {
            rt.data().brain.ledger().addFeedback(d.id, FeedbackSource.NPC, -1.0);
            close(rt, d);
        }
        rt.data().learnedBy(d.colonyId, d.citizenId).removeIf(r -> r.decisionId() == d.id);
        final NeedRecord need = rt.data().needs.get(d.needId);
        if (need != null && need.state == NeedRecord.State.LEARNING)
        {
            need.state = NeedRecord.State.OPEN;
            need.stateTick = level.getGameTime();
            need.claimedBy = "";
            BoardService.refreshNeedSign(level, need, level.getGameTime());
        }
        rt.data().setDirty();
    }

    /**
     * The learner judged its own recipe an accident (never needed) and took it down to free the slot.
     */
    public static void dropAccident(final SmartNpcRuntime rt, final ServerLevel level, final DecisionRecord d, final String why)
    {
        d.undone = true;
        d.selfRated = true;
        resultNote(rt, level, d, -1, "DROPPED by me: " + why + ".");
        if (rt.data().brain.ledger().isOpen(d.id))
        {
            rt.data().brain.ledger().addFeedback(d.id, FeedbackSource.SELF, -0.6);
            close(rt, d);
        }
        rt.data().learnedBy(d.colonyId, d.citizenId).removeIf(r -> r.decisionId() == d.id);
        rt.data().setDirty();
    }

    /** The citizen who made a LEARN decision writes down how it turned out. */
    private static void resultNote(final SmartNpcRuntime rt, final ServerLevel level, final DecisionRecord d, final int outcome, final String text)
    {
        final IColony colony = com.minecolonies.api.colony.IColonyManager.getInstance().getColonyByWorld(d.colonyId, level);
        final ICitizenData author = colony == null ? null : colony.getCitizenManager().getCivilian(d.citizenId);
        if (author != null && !d.itemId.isEmpty())
        {
            rt.notes().write(colony, author, NoteRecord.Kind.RESULT, d.itemId, d.recipeName, d.needId, outcome,
                d.recipeName + ": " + text, level.getGameTime());
        }
    }

    /**
     * Nothing fits the citizen's own building, but the item is craftable: write a LEAD so a colonist whose job
     * does fit can read it (in a journal or the colony journal) or hear it, and take the need on.
     */
    private static void writeLead(final SmartNpcRuntime rt, final IColony colony, final ServerLevel level, final NeedRecord need,
        final IDeliverable deliverable, final ICitizenData citizen, final IBuilding building, final long now)
    {
        if (rt.notes().hasAuthoredLead(colony.getID(), citizen.getId(), need.id))
        {
            return;
        }
        final IGenericRecipe recipe = RecipeOptions.anyRecipeFor(level, deliverable);
        if (recipe == null)
        {
            return;
        }
        final NoteRecord note = rt.notes().write(colony, citizen, NoteRecord.Kind.LEAD, need.itemId, need.itemName, need.id, 0,
            need.itemName + " <- " + RecipeOptions.describe(recipe) + ". Not for my " + displayName(building) + ". Need #" + need.id + ".", now);
        rt.notes().mention(level, citizen, note, CitizenChat.listeners(citizen, colony.getCitizenManager().getCitizens()));
    }

    private static String displayName(final IBuilding building)
    {
        return Component.translatable(building.getBuildingDisplayName()).getString();
    }

    private static void thankHelper(final SmartNpcRuntime rt, final IColony colony, final ServerLevel level, final NeedRecord need,
        final DecisionRecord d)
    {
        final ICitizenData requester = colony.getCitizenManager().getCivilian(need.requesterCitizenId);
        if (requester == null)
        {
            return;
        }
        final ICitizenData helper = colony.getCitizenManager().getCivilian(d.citizenId);
        final double relationship = helper == null ? 0.5 : 0.5 + 0.5 * rt.personality(requester).helpfulness();
        rt.data().brain.ledger().addFeedback(d.id, FeedbackSource.NPC, 0.3 * relationship);
        CitizenChat.say(level, requester, CitizenChat.line(rt.personality(requester), "thanks", d.citizenName, need.itemName));
    }

    private static void close(final SmartNpcRuntime rt, final DecisionRecord d)
    {
        d.closed = true;
        rt.data().brain.closeAndLearn(d.id).ifPresent(target -> log("Decision #{} closed, reward {}", d.id, String.format("%.2f", target)));
        rt.data().setDirty();
    }

    // ---- player feedback ----

    public enum PlayerVerdict
    {
        GOOD, BAD, UNDO
    }

    public static Component playerFeedback(final SmartNpcRuntime rt, final ServerLevel level, final long decisionId, final PlayerVerdict verdict)
    {
        final SmartNpcData data = rt.data();
        final DecisionRecord d = data.decisions.get(decisionId);
        if (d == null)
        {
            return Component.literal("No decision #" + decisionId + ".").withStyle(ChatFormatting.RED);
        }
        if (verdict == PlayerVerdict.UNDO)
        {
            if (!d.learn || d.undone)
            {
                return Component.literal("Nothing to undo for decision #" + decisionId + ".").withStyle(ChatFormatting.YELLOW);
            }
            final boolean removed = removeRecipe(level, d);
            d.undone = true;
            resultNote(rt, level, d, -1, "UNDONE by the player.");
            if (data.brain.ledger().isOpen(d.id))
            {
                data.brain.ledger().addFeedback(d.id, FeedbackSource.PLAYER, -2.0);
                close(rt, d);
            }
            data.setDirty();
            return Component.literal((removed ? "Removed " : "Could not find ") + d.recipeName + " in the building. "
                + "Decision #" + decisionId + " penalized.").withStyle(ChatFormatting.GOLD);
        }
        if (d.playerRated)
        {
            return Component.literal("You already rated decision #" + decisionId + ".").withStyle(ChatFormatting.YELLOW);
        }
        if (!data.brain.ledger().isOpen(d.id))
        {
            return Component.literal("Decision #" + decisionId + " is already closed; it was learned from.").withStyle(ChatFormatting.YELLOW);
        }
        data.brain.ledger().addFeedback(d.id, FeedbackSource.PLAYER, verdict == PlayerVerdict.GOOD ? 1.5 : -1.5);
        d.playerRated = true;
        data.setDirty();
        return Component.literal("Thanks! " + d.citizenName + "'s decision #" + decisionId + " marked "
            + (verdict == PlayerVerdict.GOOD ? "good" : "bad") + ".").withStyle(verdict == PlayerVerdict.GOOD ? ChatFormatting.GREEN : ChatFormatting.RED);
    }

    private static boolean removeRecipe(final ServerLevel level, final DecisionRecord d)
    {
        if (d.recipeId == null)
        {
            return false;
        }
        final IColony colony = com.minecolonies.api.colony.IColonyManager.getInstance().getColonyByWorld(d.colonyId, level);
        if (colony == null)
        {
            return false;
        }
        final IBuilding building = colony.getServerBuildingManager().getBuilding(d.building);
        if (building == null)
        {
            return false;
        }
        for (final ICraftingBuildingModule module : RecipeOptions.craftingModules(building))
        {
            for (final IToken<?> t : List.copyOf(module.getRecipes()))
            {
                if (d.recipeId.equals(tokenUuid(t)))
                {
                    module.removeRecipe(t);
                    return true;
                }
            }
        }
        return false;
    }

    static UUID tokenUuid(final IToken<?> token)
    {
        return token != null && token.getIdentifier() instanceof UUID u ? u : null;
    }

    // ---- logging ----

    private static void logSelection(final ICitizenData citizen, final NeedRecord need, final List<Candidate<Choice>> cs,
        final CandidateScorer.Selection<Choice> sel)
    {
        if (!Config.DEBUG_LOG.get())
        {
            return;
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cs.size(); i++)
        {
            final Choice c = cs.get(i).payload();
            sb.append(String.format("%n  %s %-28s heuristic %.2f score %.2f p=%.2f",
                i == sel.index() ? "->" : "  ",
                c.learn() ? "LEARN " + c.option().name() + String.format(" (cov %.2f)", c.option().coverage()) : "DEFER",
                cs.get(i).heuristic(), sel.scores()[i], sel.probabilities()[i]));
        }
        SmarterNpc.LOGGER.info("[smarternpc] {} decides on need #{} ({}x {}):{}", citizen.getName(), need.id, need.count, need.itemName, sb);
    }

    private static void log(final String msg, final Object... args)
    {
        if (Config.DEBUG_LOG.get())
        {
            SmarterNpc.LOGGER.info("[smarternpc] " + msg, args);
        }
    }
}
