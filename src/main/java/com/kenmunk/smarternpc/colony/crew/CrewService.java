package com.kenmunk.smarternpc.colony.crew;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.board.SignTexts;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.SignAssignment;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.SignText;
import com.kenmunk.smarternpc.brain.Candidate;
import com.kenmunk.smarternpc.brain.CandidateScorer;
import com.kenmunk.smarternpc.brain.CrewFeatures;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.brain.Pricing;
import com.kenmunk.smarternpc.colony.CitizenChat;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.colony.Stock;
import com.kenmunk.smarternpc.colony.career.CareerService;
import com.kenmunk.smarternpc.colony.work.Jobs;
import com.kenmunk.smarternpc.colony.work.Practice;
import com.kenmunk.smarternpc.colony.work.RecruitItems;
import com.kenmunk.smarternpc.colony.work.Wages;
import com.kenmunk.smarternpc.data.CrewData;
import com.kenmunk.smarternpc.data.CrewData.Contract;
import com.kenmunk.smarternpc.data.CrewData.Purse;
import com.kenmunk.smarternpc.data.Goodwill;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICivilianData;
import com.minecolonies.api.colony.IVisitorData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.workorders.IBuilderWorkOrder;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.core.colony.buildings.modules.BuildingResourcesModule;
import com.minecolonies.core.colony.buildings.utils.BuildingBuilderResource;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingBuilder;
import com.minecolonies.core.entity.pathfinding.navigation.EntityNavigationUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

/**
 * Feature 3: builder crews. A builder on a large job may hire jobless colonists and travelers as a paid crew; the crew
 * speeds the builder up (two builder-only mixins read {@link #multiplier}). Wages are requested through the request
 * system, taken out of the game into the builder's purse on delivery, and deducted each evening: an item sink, never
 * returned and never sent to the warehouse.
 */
public final class CrewService
{
    public enum State implements IState
    {
        CREW_SHIFT
    }

    private static final int NEAR = 8;
    private static final int PRACTICE_INTERVAL = 200;
    private static final int MIN_SHIFT_TICKS = 1000;
    private static final double MATERIALS_READY = 0.6;
    private static final long RECONSIDER_TICKS = 6000;

    private record Helper(int id, boolean traveler, double contribution, int tier, double affinity)
    {
    }

    private final SmartNpcRuntime rt;
    /** contract key → helper id → shift ticks today */
    private final Map<String, Map<Integer, Integer>> shift = new HashMap<>();
    private final Map<String, Long> lastConsidered = new HashMap<>();
    private final Map<AbstractEntityCitizen, Long> lastTick = new WeakHashMap<>();

    public CrewService(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    public static boolean enabled()
    {
        return Config.ENABLED.get() && Config.CREWS.get();
    }

    private CrewData data()
    {
        return rt.data().crews;
    }

    private static long day(final ServerLevel level)
    {
        return level.getDayTime() / 24000L;
    }

    // ---- every 100 ticks ----

    public void update(final IColony colony, final ServerLevel level)
    {
        if (!enabled())
        {
            return;
        }
        final long now = level.getGameTime();
        for (final IBuilding b : colony.getServerBuildingManager().getBuildings().values())
        {
            if (!(b instanceof BuildingBuilder bb))
            {
                continue;
            }
            final String key = CrewData.hutKey(colony.getID(), bb.getPosition());
            final Contract c = data().contracts.get(key);
            try
            {
                if (c != null)
                {
                    manage(colony, level, bb, c, key, now);
                }
                else
                {
                    consider(colony, level, bb, key, now);
                }
            }
            catch (final RuntimeException e)
            {
                SmarterNpc.LOGGER.error("[smarternpc] Crew logic failed at {}", bb.getPosition().toShortString(), e);
            }
        }
        // contracts whose hut is gone
        for (final Contract c : List.copyOf(data().contracts.values()))
        {
            if (c.colonyId == colony.getID() && !(colony.getServerBuildingManager().getBuilding(c.hut) instanceof BuildingBuilder))
            {
                end(colony, level, c, "the hut is gone", false);
            }
        }
        cleanupSigns(colony, level);
    }

    @Nullable
    private static ICitizenData builderOf(final BuildingBuilder bb)
    {
        return bb.getAllAssignedCitizen().stream().findFirst().orElse(null);
    }

    /** Share of the needed resources that are in the hut or on the way (1 when nothing is missing). */
    private static double materialsReady(final BuildingBuilder bb)
    {
        final BuildingResourcesModule mod = bb.getFirstModuleOccurance(BuildingResourcesModule.class);
        if (mod == null)
        {
            return 1;
        }
        long need = 0;
        long have = 0;
        for (final BuildingBuilderResource r : mod.getNeededResources().values())
        {
            need += r.getAmount();
            have += Math.min(r.getAmount(), r.getAvailable() + r.getAmountInDelivery());
        }
        return need <= 0 ? 1 : (double) have / need;
    }

    private static double remaining(final BuildingBuilder bb, final int size)
    {
        final BuildingResourcesModule mod = bb.getFirstModuleOccurance(BuildingResourcesModule.class);
        if (mod == null || size <= 0)
        {
            return 1;
        }
        long left = 0;
        for (final BuildingBuilderResource r : mod.getNeededResources().values())
        {
            left += r.getAmount();
        }
        return Math.max(0.05, Math.min(1, (double) left / size));
    }

    /**
     * A large job with its materials mostly in: the builder puts out an offer. It announces it in chat and walks to the
     * board to post a [Crew] sign. Volunteers come from earshot and from reading the sign; when the offer window closes,
     * the builder decides how many to hire ({@link #decideCrew}).
     */
    private void consider(final IColony colony, final ServerLevel level, final BuildingBuilder bb, final String key, final long now)
    {
        final ICitizenData builder = builderOf(bb);
        final IBuilderWorkOrder order = bb.getWorkOrder();
        if (builder == null || builder.getEntity().isEmpty() || order == null || colony.getRaiderManager().isRaided())
        {
            return;
        }
        final int size = order.getAmountOfResources();
        if (size < Config.LARGE_BUILD_RESOURCES.get() || now - lastConsidered.getOrDefault(key, Long.MIN_VALUE / 2) < RECONSIDER_TICKS)
        {
            return;
        }
        final long active = data().contracts.values().stream().filter(c -> c.colonyId == colony.getID()).count();
        if (active >= Config.MAX_CREWS_PER_COLONY.get() || materialsReady(bb) < MATERIALS_READY)
        {
            return;
        }
        lastConsidered.put(key, now);
        final Contract c = new Contract(colony.getID(), bb.getPosition());
        c.builderId = builder.getId();
        c.site = order.getLocation();
        c.orderSize = size;
        c.startTick = now;
        c.offerTick = now;
        c.state = CrewData.State.OFFERED;
        data().contracts.put(key, c);
        CitizenChat.say(level, builder, CitizenChat.line(rt.personality(builder), "crew.offer", size));
        // those in earshot can answer right away
        for (final ICitizenData listener : CitizenChat.listeners(builder, colony.getCitizenManager().getCitizens()))
        {
            volunteer(colony, level, c, listener);
        }
        final double talk2 = (double) Config.TALK_RANGE.get() * Config.TALK_RANGE.get();
        for (final ICivilianData v : colony.getVisitorManager().getCivilianDataMap().values())
        {
            if (v instanceof IVisitorData vd && vd.getEntity().isPresent() && vd.getEntity().get().distanceToSqr(builder.getEntity().get()) <= talk2)
            {
                travelerVolunteer(colony, c, vd);
            }
        }
        // and the rest read it on the board
        final BoardRecord board = BoardService.nearestBoard(rt.data(), colony.getID(), BoardService.dim(level), bb.getPosition());
        if (board != null)
        {
            rt.visits().request(builder, com.kenmunk.smarternpc.colony.VisitService.Purpose.POST, board, now);
        }
        SmarterNpc.LOGGER.info("[smarternpc] {} offers crew work on a {}-resource job ({} volunteers so far)", builder.getName(), size, c.volunteers.size());
        rt.data().setDirty();
    }

    /** A jobless colonist who heard of (or read) an offer decides, with its career brain, whether to volunteer. */
    private void volunteer(final IColony colony, final ServerLevel level, final Contract c, final ICitizenData cd)
    {
        if (c.state != CrewData.State.OFFERED || c.volunteers.containsKey(cd.getId()) || !Jobs.jobless(cd) || cd.getEntity().isEmpty()
            || onAnyContract(colony, cd.getId(), false) || rt.militia().serving(cd) || !rt.careers().available(cd))
        {
            return;
        }
        if (rt.careers().considerCrew(colony, level, cd))
        {
            c.volunteers.put(cd.getId(), false);
            rt.data().setDirty();
        }
    }

    /** Travelers are in it for the pay: they volunteer when they're fit and staying a while. */
    private void travelerVolunteer(final IColony colony, final Contract c, final IVisitorData vd)
    {
        if (!Config.TRAVELERS_MAY_WORK.get() || c.state != CrewData.State.OFFERED || c.volunteers.containsKey(vd.getId()) || vd.getEntity().isEmpty()
            || vd.getSaturation() < 5 || onAnyContract(colony, vd.getId(), true) || rt.militia().serving(vd))
        {
            return;
        }
        c.volunteers.put(vd.getId(), true);
        rt.data().setDirty();
    }

    /** A colonist read a [Crew] sign. */
    public void read(final IColony colony, final ServerLevel level, final ICitizenData reader, final BlockPos hut)
    {
        final Contract c = data().contracts.get(CrewData.hutKey(colony.getID(), hut));
        if (c != null && enabled())
        {
            volunteer(colony, level, c, reader);
        }
    }

    /** A traveler passing the board read a [Crew] sign. */
    public void travelerRead(final IColony colony, final ServerLevel level, final IVisitorData traveler, final BlockPos hut)
    {
        final Contract c = data().contracts.get(CrewData.hutKey(colony.getID(), hut));
        if (c != null && enabled())
        {
            travelerVolunteer(colony, c, traveler);
        }
    }

    /** At the board: the builder puts up (or updates) its [Crew] sign, its own if the board is full. */
    public void arrivedAtBoard(final ServerLevel level, final ICitizenData citizen, final BoardRecord board)
    {
        for (final Contract c : data().contracts.values())
        {
            if (c.colonyId == citizen.getColony().getID() && c.builderId == citizen.getId() && c.state != CrewData.State.ENDED)
            {
                if (BoardService.post(level, board, SignAssignment.crew(c.colonyId, c.hut), crewSign(citizen, c), rt.data(), citizen) != null)
                {
                    shownSign.put(CrewData.hutKey(c.colonyId, c.hut), crewSign(citizen, c).getMessage(2, false).getString()
                        + crewSign(citizen, c).getMessage(3, false).getString());
                    CitizenChat.say(level, citizen, CitizenChat.line(rt.personality(citizen), "crew.posted"));
                }
            }
        }
    }

    private static SignText crewSign(final ICitizenData builder, final Contract c)
    {
        if (c.state == CrewData.State.OFFERED)
        {
            return SignTexts.crew(builder.getName(), c.volunteers.size() + " volunteer" + (c.volunteers.size() == 1 ? "" : "s"),
                c.orderSize + " blocks");
        }
        final String item = new ItemStack(RecruitItems.item(c.wageItem)).getHoverName().getString();
        final int each = c.helpers.isEmpty() ? 0 : c.wagePerDay() / c.helpers.size();
        return SignTexts.crew(builder.getName(), c.helpers.size() + " hand" + (c.helpers.size() == 1 ? "" : "s"), each + " " + item + "/day");
    }

    /** sign key → last text shown, to rewrite only on change */
    private final Map<String, String> shownSign = new HashMap<>();

    private void refreshSign(final ServerLevel level, final ICitizenData builder, final Contract c)
    {
        final BlockPos pos = BoardService.find(rt.data(), SignAssignment.crew(c.colonyId, c.hut));
        if (pos == null)
        {
            return;
        }
        final SignText text = crewSign(builder, c);
        final String shown = text.getMessage(2, false).getString() + text.getMessage(3, false).getString();
        if (!shown.equals(shownSign.get(CrewData.hutKey(c.colonyId, c.hut))))
        {
            shownSign.put(CrewData.hutKey(c.colonyId, c.hut), shown);
            BoardService.rewrite(level, pos, text);
        }
    }

    private void takeDownSign(final ServerLevel level, final Contract c)
    {
        final BlockPos pos = BoardService.find(rt.data(), SignAssignment.crew(c.colonyId, c.hut));
        if (pos != null)
        {
            BoardService.clearSlot(level, rt.data(), pos);
        }
        shownSign.remove(CrewData.hutKey(c.colonyId, c.hut));
    }

    /** [Crew] signs whose contract has ended come down. */
    private void cleanupSigns(final IColony colony, final ServerLevel level)
    {
        for (final Map.Entry<BlockPos, SignAssignment> e : BoardService.all(rt.data(), colony.getID(), SignAssignment.Kind.CREW).entrySet())
        {
            if (!data().contracts.containsKey(CrewData.hutKey(colony.getID(), e.getValue().building())))
            {
                BoardService.clearSlot(level, rt.data(), e.getKey());
            }
        }
    }

    /** The offer window closed: the builder decides how many of the volunteers to hire (contractor brain). */
    private void decideCrew(final IColony colony, final ServerLevel level, final BuildingBuilder bb, final Contract c, final long now)
    {
        final ICitizenData builder = colony.getCitizenManager().getCivilian(c.builderId);
        final IBuilderWorkOrder order = bb.getWorkOrder();
        if (builder == null || order == null)
        {
            end(colony, level, c, "no builder or job", false);
            return;
        }
        final int size = c.orderSize;
        final double ready = materialsReady(bb);
        final List<Helper> volunteers = new ArrayList<>();
        for (final Map.Entry<Integer, Boolean> e : c.volunteers.entrySet())
        {
            final ICivilianData d = helperData(colony, e.getKey(), e.getValue());
            if (!(d instanceof ICitizenData cd) || cd.getEntity().isEmpty() || (!e.getValue() && !Jobs.jobless(cd)) || rt.militia().serving(cd))
            {
                continue;
            }
            final double skill = builderSkill(cd);
            if (e.getValue())
            {
                final ItemStack cost = ((IVisitorData) cd).getRecruitCost();
                volunteers.add(new Helper(cd.getId(), true, contribution(skill, 0.5), cost == null || cost.isEmpty() ? 5 : RecruitItems.tierOf(cost.getItem()),
                    0.5));
            }
            else
            {
                final double affinity = rt.data().relationships.get(colony.getID(), cd.getId(), builder.getId());
                volunteers.add(new Helper(cd.getId(), false, contribution(skill, affinity), Pricing.tierForLevel(skill), affinity));
            }
        }
        if (volunteers.isEmpty())
        {
            CitizenChat.say(level, builder, CitizenChat.line(rt.personality(builder), "crew.no_takers"));
            end(colony, level, c, "nobody volunteered", false);
            return;
        }
        volunteers.sort((a, b) -> Double.compare(b.contribution, a.contribution));

        final Purse purse = data().purse(colony.getID(), bb.getPosition());
        final Stock stock = new Stock(colony);
        final Personality p = rt.personality(builder);
        final int maxK = Math.min(Math.min(Config.MAX_CREW.get(), CrewFeatures.MAX_CREW), volunteers.size());
        final List<Candidate<Integer>> options = new ArrayList<>();
        final double joblessShare = joblessShare(colony);
        for (int k = 0; k <= maxK; k++)
        {
            double contribution = 0;
            double affinity = 0;
            int travelers = 0;
            int tierSum = 0;
            int wage = 0;
            for (int i = 0; i < k; i++)
            {
                final Helper h = volunteers.get(i);
                contribution += h.contribution;
                affinity += h.affinity;
                travelers += h.traveler ? 1 : 0;
                tierSum += h.tier;
                wage += Pricing.share(h.tier, Config.WAGE_SHARE.get());
            }
            final int tier = k == 0 ? 1 : Pricing.clampTier(Math.round((float) tierSum / k));
            final Item item = purse.count > 0 ? RecruitItems.item(purse.item) : RecruitItems.pick(tier, stock::inWarehouse);
            final double wageStock = wage == 0 ? 1 : Math.min(1, (stock.inWarehouse(item) + (purse.count > 0 ? purse.count : 0)) / (double) wage);
            final CrewFeatures.Facts f = new CrewFeatures.Facts(k, p, builder.getCitizenSkillHandler().getLevel(Skill.Adaptability) / 99.0,
                remaining(bb, size), size, ready, order.getWorkOrderType().ordinal(), 0, contribution, Config.MAX_CREW_SPEEDUP.get(),
                k == 0 ? 0 : (double) travelers / k, k == 0 ? 0.5 : affinity / k, Math.min(1, Pricing.weight(tier, wage) / 3.0), wageStock,
                data().payReliability(colony.getID()), joblessShare);
            options.add(new Candidate<>(CrewFeatures.encode(f), CrewFeatures.heuristic(f), k));
        }
        final CandidateScorer.Selection<Integer> sel = rt.data().crewBrain.select(options, p.temperature());
        final int k = sel.chosen().payload();
        if (Config.DEBUG_LOG.get())
        {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < options.size(); i++)
            {
                sb.append(String.format("%n    %s crew of %d  h=%.2f score=%.2f p=%.2f", i == sel.index() ? "->" : "  ", options.get(i).payload(),
                    options.get(i).heuristic(), sel.scores()[i], sel.probabilities()[i]));
            }
            SmarterNpc.LOGGER.info("[smarternpc] {} considers a crew for a {}-resource job:{}", builder.getName(), size, sb);
        }
        if (k == 0)
        {
            CitizenChat.say(level, builder, CitizenChat.line(p, "crew.no_takers"));
            end(colony, level, c, "decided to work alone", false);
            return;
        }
        int tierSum = 0;
        for (int i = 0; i < k; i++)
        {
            final Helper h = volunteers.get(i);
            c.helpers.put(h.id, h.traveler);
            c.dayWage.put(h.id, Pricing.share(h.tier, Config.WAGE_SHARE.get()));
            tierSum += h.tier;
        }
        c.wageTier = Pricing.clampTier(Math.round((float) tierSum / k));
        final Item item = purse.count > 0 ? RecruitItems.item(purse.item) : RecruitItems.pick(c.wageTier, stock::inWarehouse);
        c.wageItem = RecruitItems.id(item);
        c.decisionId = rt.data().crewBrain.ledger().open(sel.chosen(), sel.chosenProbability(), now, 5L * 24000L);
        c.state = CrewData.State.WAITING_FOR_WAGES;
        c.volunteers.clear();
        topUp(colony, bb, builder, c, purse, now);
        refreshSign(level, builder, c);

        final MutableComponent wageText = Component.literal(c.wagePerDay() / k + " ").append(new ItemStack(item).getHoverName());
        CitizenChat.say(level, builder, CitizenChat.line(p, "crew.hiring", k, wageText).append(buttons(c)));
        for (final int id : c.helpers.keySet())
        {
            final ICivilianData h = helperData(colony, id, c.helpers.get(id));
            if (h instanceof ICitizenData hc)
            {
                if (!c.helpers.get(id))
                {
                    rt.careers().joinedCrew(hc, now);
                }
                CitizenChat.say(level, hc, CitizenChat.line(rt.personality(hc), c.helpers.get(id) ? "crew.traveler_joins" : "crew.joins", builder.getName()));
            }
        }
        SmarterNpc.LOGGER.info("[smarternpc] {} hires a crew of {} at {} {}/day", builder.getName(), k, c.wagePerDay(), c.wageItem);
        rt.data().setDirty();
    }

    private double joblessShare(final IColony colony)
    {
        int adults = 0;
        int jobless = 0;
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            if (!c.isChild())
            {
                adults++;
                jobless += c.getWorkBuilding() == null ? 1 : 0;
            }
        }
        return adults == 0 ? 0 : (double) jobless / adults;
    }

    private static double builderSkill(final ICitizenData c)
    {
        return (c.getCitizenSkillHandler().getLevel(Skill.Adaptability) + c.getCitizenSkillHandler().getLevel(Skill.Athletics)) / 2.0;
    }

    private static double contribution(final double skill, final double affinity)
    {
        return 0.15 + 0.25 * skill / 50.0 + 0.05 * (affinity - 0.5);
    }

    private boolean onAnyContract(final IColony colony, final int id, final boolean traveler)
    {
        for (final Contract c : data().contracts.values())
        {
            if (c.colonyId == colony.getID() && c.helpers.containsKey(id) && c.helpers.get(id) == traveler)
            {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static ICivilianData helperData(final IColony colony, final int id, final boolean traveler)
    {
        return traveler ? colony.getVisitorManager().getVisitor(id) : colony.getCitizenManager().getCivilian(id);
    }

    private MutableComponent buttons(final Contract c)
    {
        return CareerService.feedback("crew", c.decisionId).append(" ").append(CareerService.button("Call off", ChatFormatting.GOLD,
            "/smartnpc crew calloff " + c.colonyId + " " + c.hut.getX() + " " + c.hut.getY() + " " + c.hut.getZ(),
            "Cancel the wage request and send the crew home. The purse is never returned; it waits for the builder's next crew."));
    }

    // ---- an active contract ----

    private void manage(final IColony colony, final ServerLevel level, final BuildingBuilder bb, final Contract c, final String key, final long now)
    {
        final ICitizenData builder = colony.getCitizenManager().getCivilian(c.builderId);
        if (builder == null || builder.getWorkBuilding() != bb)
        {
            end(colony, level, c, "the builder is gone", false);
            return;
        }
        if (bb.getWorkOrder() == null)
        {
            end(colony, level, c, "the job is done", true);
            return;
        }
        if (c.state == CrewData.State.OFFERED)
        {
            // collecting volunteers from chat and the [Crew] sign
            if (now - c.offerTick >= Config.CREW_OFFER_TICKS.get())
            {
                decideCrew(colony, level, bb, c, now);
            }
            else
            {
                refreshSign(level, builder, c);
            }
            return;
        }
        refreshSign(level, builder, c);
        // drop helpers who left (travelers who moved on, colonists who found work)
        c.helpers.entrySet().removeIf(e -> {
            final ICivilianData h = helperData(colony, e.getKey(), e.getValue());
            return h == null || (!e.getValue() && h instanceof ICitizenData hc && hc.getWorkBuilding() != null);
        });
        c.dayWage.keySet().retainAll(c.helpers.keySet());
        if (c.helpers.isEmpty())
        {
            end(colony, level, c, "the crew has gone", true);
            return;
        }
        final Purse purse = data().purse(colony.getID(), bb.getPosition());
        final Item item = RecruitItems.item(c.wageItem);
        if (c.request != null)
        {
            final RequestState st = Wages.state(colony, c.request);
            if (st != null && Wages.DELIVERED.contains(st))
            {
                final int n = Wages.collect(bb, builder, item, c.requested, c.request);
                if (!purse.item.equals(c.wageItem))
                {
                    purse.item = c.wageItem;
                    purse.count = 0;
                }
                purse.count += n;
                c.request = null;
                data().payRecord.computeIfAbsent(colony.getID(), k -> new int[2])[0]++;
                if (c.state == CrewData.State.WAITING_FOR_WAGES)
                {
                    c.state = CrewData.State.WORKING;
                    CitizenChat.say(level, builder, CitizenChat.line(rt.personality(builder), "crew.wages_in"));
                }
                rt.data().setDirty();
            }
            else if (st == null || Wages.REFUSED.contains(st) || (now - c.requestTick > 24000 && purse.count < c.wagePerDay()))
            {
                data().payRecord.computeIfAbsent(colony.getID(), k -> new int[2])[1]++;
                rt.data().crewBrain.ledger().addFeedback(c.decisionId, FeedbackSource.OUTCOME, -0.8);
                Wages.cancel(colony, c.request);
                c.request = null;
                CitizenChat.say(level, builder, CitizenChat.line(rt.personality(builder), "crew.no_wages"));
                end(colony, level, c, "no wages came in", false);
                return;
            }
        }
        final long day = day(level);
        final long time = level.getDayTime() % 24000L;
        if (c.state == CrewData.State.WORKING && c.workingDay != day && time < 11000)
        {
            if (purse.count >= c.wagePerDay() && materialsReady(bb) >= 0.3)
            {
                c.workingDay = day;
                shift.put(key, new HashMap<>());
            }
            else if (materialsReady(bb) < 0.3 && c.lastPayDay != day)
            {
                c.lastPayDay = day; // no shift today
                rt.data().crewBrain.ledger().addFeedback(c.decisionId, FeedbackSource.OUTCOME, -0.1);
            }
        }
        if (c.workingDay == day && c.lastPayDay != day && time >= 12000)
        {
            pay(colony, level, bb, builder, c, key, purse);
            c.lastPayDay = day;
            topUp(colony, bb, builder, c, purse, now);
        }
    }

    private void topUp(final IColony colony, final BuildingBuilder bb, final ICitizenData builder, final Contract c, final Purse purse, final long now)
    {
        if (c.request != null)
        {
            return;
        }
        final int have = purse.item.equals(c.wageItem) ? purse.count : 0;
        if (have >= c.wagePerDay() && c.state != CrewData.State.WAITING_FOR_WAGES)
        {
            return;
        }
        final int need = c.wagePerDay() * Config.CONTRACT_DAYS.get() - have;
        if (need <= 0)
        {
            c.state = CrewData.State.WORKING;
            return;
        }
        c.request = Wages.request(bb, builder, RecruitItems.item(c.wageItem), need);
        c.requested = need;
        c.requestTick = now;
    }

    /** Evening pay: each helper who worked gets its day's wage, deducted from the purse and destroyed. */
    private void pay(final IColony colony, final ServerLevel level, final BuildingBuilder bb, final ICitizenData builder, final Contract c, final String key,
        final Purse purse)
    {
        final Map<Integer, Integer> worked = shift.getOrDefault(key, Map.of());
        int paid = 0;
        for (final Map.Entry<Integer, Boolean> e : c.helpers.entrySet())
        {
            if (worked.getOrDefault(e.getKey(), 0) < MIN_SHIFT_TICKS)
            {
                continue;
            }
            final int wage = c.dayWage.getOrDefault(e.getKey(), 1);
            if (purse.count < wage)
            {
                c.unpaid++;
                rt.data().crewBrain.ledger().addFeedback(c.decisionId, FeedbackSource.OUTCOME, -0.3);
                continue;
            }
            purse.count -= wage; // the wage leaves the game: an item sink
            c.itemsPaid += wage;
            paid++;
            final ICivilianData h = helperData(colony, e.getKey(), e.getValue());
            if (e.getValue() && h instanceof IVisitorData v)
            {
                final ItemStack cost = v.getRecruitCost();
                if (cost != null && !cost.isEmpty())
                {
                    final ItemStack cheaper = cost.copy();
                    cheaper.setCount(Math.max(1, (int) Math.round(cost.getCount() * (1 - Config.CREW_RECRUIT_DISCOUNT.get()))));
                    v.setRecruitCosts(cheaper);
                }
            }
            else if (h instanceof ICitizenData hc)
            {
                final Goodwill g = rt.data().goodwillOf(colony.getID(), hc.getId());
                g.value = Math.min(1, g.current(level.getGameTime()) + 0.03);
            }
        }
        c.daysWorked++;
        if (paid > 0)
        {
            CitizenChat.say(level, builder, CitizenChat.line(rt.personality(builder), "crew.paid"));
        }
        shift.remove(key);
        rt.data().setDirty();
    }

    private void end(final IColony colony, final ServerLevel level, final Contract c, final String why, final boolean finished)
    {
        c.state = CrewData.State.ENDED;
        takeDownSign(level, c);
        data().contracts.remove(CrewData.hutKey(c.colonyId, c.hut));
        shift.remove(CrewData.hutKey(c.colonyId, c.hut));
        if (c.request != null)
        {
            Wages.cancel(colony, c.request);
            c.request = null;
        }
        if (c.decisionId >= 0)
        {
            final double saved = Math.min(1.0, c.ticksSaved / Math.max(1.0, c.orderSize * 8.0));
            rt.data().crewBrain.ledger().addFeedback(c.decisionId, FeedbackSource.OUTCOME, saved
                - 0.05 * Pricing.weight(c.wageTier, c.itemsPaid));
            rt.data().crewBrain.closeAndLearn(c.decisionId);
        }
        final ICitizenData builder = colony.getCitizenManager().getCivilian(c.builderId);
        if (builder != null && finished)
        {
            CitizenChat.say(level, builder, CitizenChat.line(rt.personality(builder), "crew.done"));
        }
        SmarterNpc.LOGGER.info("[smarternpc] Crew at {} ended ({}): {} days, {} items paid, {} ticks saved", c.hut.toShortString(), why,
            c.daysWorked, c.itemsPaid, (int) c.ticksSaved);
        rt.data().setDirty();
    }

    /** The player's [Call off]: cancel the wage request and send the crew home. The purse isn't returned. */
    public Component callOff(final ServerLevel level, final int colonyId, final net.minecraft.core.BlockPos hut)
    {
        final Contract c = data().contracts.get(CrewData.hutKey(colonyId, hut));
        final IColony colony = com.minecolonies.api.colony.IColonyManager.getInstance().getColonyByWorld(colonyId, level);
        if (c == null || colony == null)
        {
            return Component.literal("No crew there.");
        }
        rt.data().crewBrain.ledger().addFeedback(c.decisionId, FeedbackSource.PLAYER, -2.0);
        end(colony, level, c, "called off by the player", false);
        return Component.literal("Crew called off. The purse stays with the builder for its next crew.");
    }

    public boolean rate(final long id, final boolean good)
    {
        return rt.data().crewBrain.ledger().addFeedback(id, FeedbackSource.PLAYER, good ? 1.5 : -1.5);
    }

    // ---- the crew's shift (citizens and travelers) ----

    @Nullable
    private Contract contractOf(final ICivilianData d)
    {
        final boolean traveler = d instanceof IVisitorData;
        for (final Contract c : data().contracts.values())
        {
            if (c.colonyId == d.getColony().getID() && Boolean.valueOf(traveler).equals(c.helpers.get(d.getId())))
            {
                return c;
            }
        }
        return null;
    }

    /** On a crew that works today, during the working day. */
    public boolean onShift(final ICivilianData d)
    {
        if (!enabled() || d == null)
        {
            return false;
        }
        final Contract c = contractOf(d);
        if (c == null || c.state != CrewData.State.WORKING || !(d.getColony().getWorld() instanceof ServerLevel level))
        {
            return false;
        }
        final long time = level.getDayTime() % 24000L;
        return c.workingDay == day(level) && time < 12000 && !d.getColony().getRaiderManager().isRaided();
    }

    public boolean wantsShift(final AbstractEntityCitizen e)
    {
        final SmartNpcRuntime r = SmartNpcRuntime.get();
        return r != null && e.getCitizenData() != null && onShift(e.getCitizenData());
    }

    /** One tick of a helper's shift. @return the next state ({@code idle} when the shift is over) */
    public IState tickShift(final AbstractEntityCitizen e, final IState idle)
    {
        final ICivilianData d = e.getCitizenData();
        final Contract c = d == null ? null : contractOf(d);
        if (c == null || !onShift(d))
        {
            return idle;
        }
        final ICitizenData builder = d.getColony().getCitizenManager().getCivilian(c.builderId);
        final Optional<AbstractEntityCitizen> be = builder == null ? Optional.empty() : builder.getEntity();
        final net.minecraft.core.BlockPos goal = be.map(AbstractEntityCitizen::blockPosition).orElse(c.site);
        final double d2 = e.blockPosition().distSqr(goal);
        if (d2 > 16)
        {
            EntityNavigationUtils.walkToPos(e, goal, 3, false);
        }
        else
        {
            e.getNavigation().stop();
            be.ifPresent(b -> e.getLookControl().setLookAt(b, 30, 30));
            if (e.getRandom().nextInt(10) == 0)
            {
                e.swing(InteractionHand.MAIN_HAND);
            }
        }
        final long now = e.level().getGameTime();
        final long last = lastTick.getOrDefault(e, now);
        lastTick.put(e, now);
        final int elapsed = (int) Math.min(200, Math.max(0, now - last));
        if (d2 <= NEAR * NEAR && elapsed > 0)
        {
            final String key = CrewData.hutKey(c.colonyId, c.hut);
            final Map<Integer, Integer> m = shift.computeIfAbsent(key, k -> new HashMap<>());
            final int before = m.getOrDefault(d.getId(), 0);
            m.put(d.getId(), before + elapsed);
            if (d instanceof ICitizenData cd && !(d instanceof IVisitorData))
            {
                rt.careers().record(cd).crewTicks += elapsed;
                if ((before + elapsed) / PRACTICE_INTERVAL > before / PRACTICE_INTERVAL)
                {
                    Practice.award(cd, builder == null ? null : builder.getWorkBuilding(), Skill.Adaptability, Skill.Athletics,
                        Config.APPRENTICE_XP_PER_PRACTICE.get());
                }
            }
        }
        return State.CREW_SHIFT;
    }

    // ---- the speed-up, read by the builder mixins ----

    /** The crew multiplier for this builder right now (1 when it has no crew at hand). */
    public static double multiplier(@Nullable final AbstractEntityCitizen builder)
    {
        final SmartNpcRuntime r = SmartNpcRuntime.get();
        if (r == null || builder == null || !enabled() || builder.getCitizenData() == null || !(builder.level() instanceof ServerLevel))
        {
            return 1.0;
        }
        final ICitizenData bd = builder.getCitizenData();
        final IBuilding hut = bd.getWorkBuilding();
        if (hut == null)
        {
            return 1.0;
        }
        final Contract c = r.data().crews.contracts.get(CrewData.hutKey(bd.getColony().getID(), hut.getPosition()));
        if (c == null || c.state != CrewData.State.WORKING || c.workingDay != day((ServerLevel) builder.level()))
        {
            return 1.0;
        }
        double sum = 0;
        for (final Map.Entry<Integer, Boolean> e : c.helpers.entrySet())
        {
            final ICivilianData h = helperData(bd.getColony(), e.getKey(), e.getValue());
            if (h instanceof ICitizenData hc && hc.getEntity().isPresent() && hc.getEntity().get().distanceToSqr(builder) <= NEAR * NEAR)
            {
                sum += contribution(builderSkill(hc), r.data().relationships.get(bd.getColony().getID(), bd.getId(), hc.getId()));
            }
        }
        return Math.min(Config.MAX_CREW_SPEEDUP.get(), 1 + sum);
    }

    /** Ticks a crew saved its builder (the contractor brain's reward). */
    public static void saved(@Nullable final AbstractEntityCitizen builder, final double ticks)
    {
        final SmartNpcRuntime r = SmartNpcRuntime.get();
        if (r == null || builder == null || builder.getCitizenData() == null || builder.getCitizenData().getWorkBuilding() == null || ticks <= 0)
        {
            return;
        }
        final ICitizenData bd = builder.getCitizenData();
        final Contract c = r.data().crews.contracts.get(CrewData.hutKey(bd.getColony().getID(), bd.getWorkBuilding().getPosition()));
        if (c != null)
        {
            c.ticksSaved += ticks;
        }
    }

    public List<Contract> contracts(final int colonyId)
    {
        final List<Contract> out = new ArrayList<>();
        for (final Contract c : data().contracts.values())
        {
            if (c.colonyId == colonyId)
            {
                out.add(c);
            }
        }
        return out;
    }
}
