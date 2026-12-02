package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.NoteRecord;
import com.kenmunk.smarternpc.notes.NoteService;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.crafting.GenericRecipe;
import com.minecolonies.api.crafting.IGenericRecipe;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

import javax.annotation.Nullable;

/**
 * Colonists rate each other's learning. When a colonist hears or reads a LEARNED note while the decision is still
 * open, it judges it from its own point of view, and the rating becomes NPC feedback for the brain:
 * <ul>
 *     <li>the requester's own people are glad someone stepped up (+)</li>
 *     <li>what the rater's own notes say about the item (RESULT notes, +/-)</li>
 *     <li>taking another hut's trade (-), resented most by that hut's own workers</li>
 *     <li>using the hut's last free recipe slot (-)</li>
 *     <li>temperament: helpful colonists are generous; conservative ones dislike learning with few ingredients on hand</li>
 * </ul>
 * Each colonist rates a decision once, and at most {@code maxPeerRatings} colonists rate it.
 */
public final class PeerReview
{
    private PeerReview()
    {
    }

    public static void consider(final SmartNpcRuntime rt, final ICitizenData rater, final NoteRecord note)
    {
        if (note.kind != NoteRecord.Kind.LEARNED || note.authorId == rater.getId())
        {
            return;
        }
        final DecisionRecord d = decisionOf(rt, note);
        if (d == null || !rt.data().brain.ledger().isOpen(d.id) || d.raters.size() >= Config.MAX_PEER_RATINGS.get()
            || d.raters.contains(rater.getId()))
        {
            return;
        }
        d.raters.add(rater.getId());

        final IColony colony = rater.getColony();
        final IBuilding raterHut = rater.getWorkBuilding();
        final NeedRecord need = rt.data().needs.get(d.needId);
        final Personality p = rt.personality(rater);
        double score = 0;

        if (need != null && (need.requesterCitizenId == rater.getId()
            || (raterHut != null && raterHut.getPosition().equals(need.requesterBuilding))))
        {
            score += 0.5;
        }
        final NoteService.Evidence ev = rt.notes().evidence(rater, d.itemId);
        score += 0.4 * ev.outcome();

        final IBuilding hut = colony.getServerBuildingManager().getBuilding(d.building);
        final IBuilding owner = hut == null ? null : tradeOwner(colony, hut, d);
        if (owner != null)
        {
            score -= raterHut != null && raterHut.getPosition().equals(owner.getPosition()) ? 0.8 : 0.4;
        }
        if (hut != null)
        {
            boolean full = true;
            for (final ICraftingBuildingModule m : RecipeOptions.craftingModules(hut))
            {
                full &= RecipeOptions.capacity(m, colony).full();
            }
            if (full)
            {
                score -= 0.15;
            }
        }
        score += 0.2 * (p.helpfulness() - 0.5);
        score -= 0.2 * p.conservatism() * (1.0 - d.bestLearnCoverage);
        score = Math.max(-1.0, Math.min(1.0, score));

        d.peerSum += score;
        rt.data().brain.ledger().addFeedback(d.id, FeedbackSource.NPC, score);
        rt.data().setDirty();
        SmarterNpc.LOGGER.info("[smarternpc] {} rates {}'s learning of {} (decision #{}): {}", rater.getName(), d.citizenName,
            d.recipeName, d.id, String.format("%+.2f", score));

        if (Math.abs(score) >= 0.3 && rater.getEntity().isPresent() && rater.getEntity().get().level() instanceof ServerLevel level)
        {
            if (owner != null && score < 0)
            {
                CitizenChat.say(level, rater, CitizenChat.line(p, "rate_trade", d.citizenName, d.recipeName,
                    Component.translatable(owner.getBuildingDisplayName())));
            }
            else
            {
                CitizenChat.say(level, rater, CitizenChat.line(p, score > 0 ? "rate_good" : "rate_bad", d.citizenName, d.recipeName));
            }
        }
    }

    @Nullable
    private static DecisionRecord decisionOf(final SmartNpcRuntime rt, final NoteRecord note)
    {
        for (final DecisionRecord d : rt.data().decisions.values())
        {
            if (d.learn && !d.undone && d.colonyId == note.colonyId && d.citizenId == note.authorId && d.needId == note.needId)
            {
                return d;
            }
        }
        return null;
    }

    @Nullable
    private static IBuilding tradeOwner(final IColony colony, final IBuilding hut, final DecisionRecord d)
    {
        for (final ICraftingBuildingModule m : RecipeOptions.craftingModules(hut))
        {
            for (final IToken<?> t : m.getRecipes())
            {
                if (d.recipeId != null && d.recipeId.equals(DecisionService.tokenUuid(t)))
                {
                    try
                    {
                        final IGenericRecipe recipe = GenericRecipe.of(t);
                        return recipe == null ? null : Charter.tradeOwner(colony, hut, m, recipe);
                    }
                    catch (final RuntimeException e)
                    {
                        return null;
                    }
                }
            }
        }
        return null;
    }
}
