package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.notes.NoteService;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Before a colonist commits to learning a recipe, the colonists it affects weigh in from their own needs: the
 * requester (through the board, wherever it is) and everyone within earshot who works in a hut.
 * <ul>
 *     <li><b>for</b>: their hut has an open request for the product, or they're the one who asked for it</li>
 *     <li><b>against</b>: the recipe would use materials their hut is itself waiting for, while the warehouse is short
 *     of them</li>
 *     <li>their own notes about the item lean them either way; helpful colonists lean towards yes</li>
 * </ul>
 * If the objections outweigh the support, the learner backs down. Either way, the vote is NPC feedback on the
 * decision, so the brain learns what the colony would agree to.
 */
public final class Consultation
{
    private static final int MAX_VOTERS = 6;
    private static final double VOTE_THRESHOLD = 0.2;

    /**
     * @param score     sum of the votes, each in [-1, 1]
     * @param approvals voters in favour
     * @param objections voters against
     */
    public record Result(double score, int approvals, int objections, Set<Integer> voters)
    {
        public boolean rejected()
        {
            return objections > approvals && score < -0.3;
        }
    }

    private Consultation()
    {
    }

    public static Result consult(final SmartNpcRuntime rt, final ServerLevel level, final IColony colony, final ICitizenData learner,
        final NeedRecord need, final RecipeOptions.Option option, final Stock stock)
    {
        final Set<ICitizenData> voters = new LinkedHashSet<>();
        if (need.requesterCitizenId >= 0 && need.requesterCitizenId != learner.getId())
        {
            final ICitizenData requester = colony.getCitizenManager().getCivilian(need.requesterCitizenId);
            if (requester != null)
            {
                voters.add(requester);
            }
        }
        for (final ICitizenData c : CitizenChat.listeners(learner, colony.getCitizenManager().getCitizens()))
        {
            if (voters.size() >= MAX_VOTERS)
            {
                break;
            }
            if (c.getWorkBuilding() != null)
            {
                voters.add(c);
            }
        }

        final ItemStack output = option.recipe().getPrimaryOutput();
        final String outputId = NoteService.itemId(output);
        double score = 0;
        int approvals = 0;
        int objections = 0;
        final Set<Integer> ids = new LinkedHashSet<>();
        ICitizenData loudestFor = null;
        ICitizenData loudestAgainst = null;
        double maxFor = 0;
        double maxAgainst = 0;
        String againstWhat = "";

        for (final ICitizenData v : voters)
        {
            final Personality p = rt.personality(v);
            final IBuilding hut = v.getWorkBuilding();
            double vote = 0.15 * (p.helpfulness() - 0.5);
            String competing = "";
            if (v.getId() == need.requesterCitizenId || (hut != null && hut.getPosition().equals(need.requesterBuilding)))
            {
                vote += 0.7;
            }
            for (final IDeliverable wanted : openRequests(v))
            {
                if (wanted.matches(output))
                {
                    vote += 0.5;
                    continue;
                }
                for (final List<ItemStack> slot : option.recipe().getInputs())
                {
                    final ItemStack input = slot.stream().filter(s -> !s.isEmpty()).findFirst().orElse(ItemStack.EMPTY);
                    if (!input.isEmpty() && wanted.matches(input) && stock.inWarehouse(input.getItem()) < 2 * Math.max(1, need.count))
                    {
                        vote -= 0.5;
                        competing = input.getHoverName().getString();
                        break;
                    }
                }
            }
            vote += 0.3 * rt.notes().evidence(v, outputId).outcome();
            vote = Math.max(-1, Math.min(1, vote));
            score += vote;
            ids.add(v.getId());
            if (vote > VOTE_THRESHOLD)
            {
                approvals++;
                if (vote > maxFor)
                {
                    maxFor = vote;
                    loudestFor = v;
                }
            }
            else if (vote < -VOTE_THRESHOLD)
            {
                objections++;
                if (-vote > maxAgainst)
                {
                    maxAgainst = -vote;
                    loudestAgainst = v;
                    againstWhat = competing;
                }
            }
        }

        final Result result = new Result(score, approvals, objections, ids);
        if (!voters.isEmpty())
        {
            SmarterNpc.LOGGER.info("[smarternpc] {} consulted {} colonist(s) about learning {}: {} for, {} against (score {})",
                learner.getName(), voters.size(), option.name(), approvals, objections, String.format("%+.2f", score));
        }
        // the strongest voices speak up (only those near players are heard)
        if (loudestAgainst != null)
        {
            CitizenChat.say(level, loudestAgainst, CitizenChat.line(rt.personality(loudestAgainst), "object", learner.getName(), option.name(),
                againstWhat.isEmpty() ? Component.literal(option.name()) : Component.literal(againstWhat)));
        }
        if (loudestFor != null && !result.rejected())
        {
            CitizenChat.say(level, loudestFor, CitizenChat.line(rt.personality(loudestFor), "approve", learner.getName(), option.name()));
        }
        return result;
    }

    private static List<IDeliverable> openRequests(final ICitizenData v)
    {
        final List<IDeliverable> out = new ArrayList<>();
        final IBuilding hut = v.getWorkBuilding();
        if (hut == null)
        {
            return out;
        }
        try
        {
            for (final int id : new int[] {v.getId(), -1})
            {
                for (final IRequest<?> r : hut.getOpenRequests(id))
                {
                    if (r.getRequest() instanceof IDeliverable d)
                    {
                        out.add(d);
                    }
                }
            }
        }
        catch (final RuntimeException ignored)
        {
            // no request data
        }
        return out;
    }
}
