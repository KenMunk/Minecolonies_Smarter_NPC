package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.board.SignTexts;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.SignAssignment;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.entity.ai.statemachine.AITarget;
import com.minecolonies.api.entity.ai.statemachine.states.CitizenAIState;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.ai.statemachine.tickratestatemachine.ITickRateStateMachine;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.minecolonies.core.entity.pathfinding.navigation.EntityNavigationUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Walking to the Need Board. Adds a {@link SmartState#BOARD_VISIT} state to each citizen's MineColonies AI,
 * using the same mechanism MineColonies uses for its own wander/sleep/eat tasks. MineColonies still decides
 * sleep, eating, sickness and fleeing; those interrupt a visit, which resumes later.
 */
public final class VisitService
{
    public enum Purpose
    {
        /** Post this citizen's needs (and its building's [Can Make] sign). */
        POST,
        /** Read every sign closely: the same details a player's right-click shows. */
        STUDY
    }

    /** The extra AI state. */
    public enum SmartState implements IState
    {
        BOARD_VISIT
    }

    private record Visit(Purpose purpose, String boardKey, long startTick, int attempts)
    {
    }

    private static final Set<EntityCitizen> REGISTERED = Collections.newSetFromMap(new WeakHashMap<>());

    private final SmartNpcRuntime rt;
    private final Map<String, Visit> visits = new HashMap<>();
    private final Map<String, Long> lastStudy = new HashMap<>();
    /** citizen key → posts to make on arrival (when the board had no room and the citizen will put up its own sign) */
    private final Map<String, List<java.util.function.Consumer<ServerLevel>>> pendingPosts = new HashMap<>();

    VisitService(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    /** Walks the citizen to the board to make a post there (where it can put up a sign of its own). */
    public void postLater(final ICitizenData citizen, final BoardRecord board, final java.util.function.Consumer<ServerLevel> post)
    {
        if (citizen.getEntity().isEmpty())
        {
            return;
        }
        pendingPosts.computeIfAbsent(SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId()), k -> new java.util.ArrayList<>()).add(post);
        request(citizen, Purpose.POST, board, citizen.getColony().getWorld().getGameTime());
    }

    // ---- AI registration ----

    /**
     * Adds the board-visit transitions to a citizen's AI. Called when the entity joins the world, which can be
     * before the server (and our runtime) has started, so the transitions look the runtime up on every check.
     */
    public static void register(final EntityCitizen citizen)
    {
        final ITickRateStateMachine<IState> ai = citizen.getCitizenAI();
        if (ai == null || !REGISTERED.add(citizen))
        {
            return;
        }
        // Tick rates are deliberately not multiples of MineColonies' own (5/10) so both get their turn.
        // protests come first: a citizen in a protest leaves work (MineColonies' own sleep/eat/flee still win)
        ai.addTransition(new AITarget<IState>(CitizenAIState.WORKING, () -> protesting(citizen), () -> ProtestService.ProtestState.PROTEST, 23));
        ai.addTransition(new AITarget<IState>(CitizenAIState.IDLE, () -> protesting(citizen), () -> ProtestService.ProtestState.PROTEST, 23));
        ai.addTransition(new AITarget<IState>(ProtestService.ProtestState.PROTEST, () -> true, () -> tickProtest(citizen), 5));
        ai.addTransition(new AITarget<IState>(CitizenAIState.WORKING, () -> wantsVisit(citizen), () -> SmartState.BOARD_VISIT, 37));
        ai.addTransition(new AITarget<IState>(CitizenAIState.IDLE, () -> wantsVisit(citizen), () -> SmartState.BOARD_VISIT, 37));
        ai.addTransition(new AITarget<IState>(SmartState.BOARD_VISIT, () -> true, () -> tickVisit(citizen), 7));
    }

    private static boolean protesting(final EntityCitizen citizen)
    {
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        return rt != null && citizen.getCitizenData() != null && rt.protests().protesting(citizen.getCitizenData());
    }

    private static IState tickProtest(final EntityCitizen citizen)
    {
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        return rt == null ? CitizenAIState.IDLE : rt.protests().tick(citizen);
    }

    private static boolean wantsVisit(final EntityCitizen citizen)
    {
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        return rt != null && rt.visits().wants(citizen);
    }

    private static IState tickVisit(final EntityCitizen citizen)
    {
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        return rt == null ? CitizenAIState.IDLE : rt.visits().tick(citizen);
    }

    private boolean wants(final EntityCitizen citizen)
    {
        if (!Config.ENABLED.get() || citizen.getCitizenData() == null)
        {
            return false;
        }
        final ICitizenData data = citizen.getCitizenData();
        return visits.containsKey(SmartNpcData.citizenKey(data.getColony().getID(), data.getId()));
    }

    private IState tick(final EntityCitizen citizen)
    {
        final ICitizenData cd = citizen.getCitizenData();
        if (cd == null || !(citizen.level() instanceof ServerLevel level))
        {
            return CitizenAIState.IDLE;
        }
        final String key = SmartNpcData.citizenKey(cd.getColony().getID(), cd.getId());
        final Visit visit = visits.get(key);
        final BoardRecord board = visit == null ? null : rt.data().boards.get(visit.boardKey());
        if (visit == null || board == null)
        {
            visits.remove(key);
            return CitizenAIState.IDLE;
        }
        final long now = level.getGameTime();
        if (now - visit.startTick() > Config.VISIT_TIMEOUT_TICKS.get())
        {
            visits.remove(key);
            if (visit.attempts() >= 2)
            {
                // Can't reach the board: post anyway so needs aren't lost (logged so pathing issues show up).
                SmarterNpc.LOGGER.info("[smarternpc] {} could not reach the board at {}; posting without walking", cd.getName(), board.anchor);
                arrive(level, cd, board, visit.purpose());
            }
            else
            {
                visits.put(key, new Visit(visit.purpose(), visit.boardKey(), now + 600, visit.attempts() + 1));
            }
            return CitizenAIState.IDLE;
        }
        if (now < visit.startTick())
        {
            return CitizenAIState.IDLE; // waiting to retry
        }
        if (EntityNavigationUtils.walkToPos(citizen, board.anchor, 3, true))
        {
            visits.remove(key);
            arrive(level, cd, board, visit.purpose());
            return CitizenAIState.IDLE;
        }
        return SmartState.BOARD_VISIT;
    }

    // ---- requests ----

    public void request(final ICitizenData citizen, final Purpose purpose, final BoardRecord board, final long now)
    {
        final String key = SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId());
        final Visit existing = visits.get(key);
        if (existing != null && (existing.purpose() == Purpose.POST || purpose == Purpose.STUDY))
        {
            return; // POST already pending (it studies too), or a STUDY can't upgrade anything
        }
        visits.put(key, new Visit(purpose, SmartNpcData.boardKey(board.dimension, board.anchor), now, 0));
    }

    public boolean hasVisit(final ICitizenData citizen)
    {
        return visits.containsKey(SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId()));
    }

    /** Curious and helpful crafters sometimes walk over to study the board. Called every glance cycle. */
    public void maybeStudy(final ICitizenData citizen, final BoardRecord board, final long now)
    {
        final IBuilding work = citizen.getWorkBuilding();
        if (work == null || RecipeOptions.craftingModules(work).isEmpty() || hasVisit(citizen))
        {
            return;
        }
        final String key = SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId());
        if (now - lastStudy.getOrDefault(key, -100000L) < 12000)
        {
            return;
        }
        final var p = rt.personality(citizen);
        final double chance = 0.015 * (p.curiosity() + p.helpfulness());
        if (rt.data().brain.rng().nextDouble() < chance)
        {
            lastStudy.put(key, now);
            request(citizen, Purpose.STUDY, board, now);
        }
    }

    public int pendingCount()
    {
        return visits.size();
    }

    // ---- at the board ----

    private void arrive(final ServerLevel level, final ICitizenData citizen, final BoardRecord board, final Purpose purpose)
    {
        final SmartNpcData data = rt.data();
        final long now = level.getGameTime();
        final IColony colony = citizen.getColony();

        // 1. post this citizen's building's needs
        final IBuilding work = citizen.getWorkBuilding();
        for (final NeedRecord need : List.copyOf(data.needs.values()))
        {
            final boolean mine = need.requesterCitizenId == citizen.getId() || (work != null && need.requesterBuilding.equals(work.getPosition()));
            if (mine && need.colonyId == colony.getID() && need.isActive() && need.signPos == null)
            {
                if (BoardService.postNeed(level, board, need, data, now, citizen))
                {
                    CitizenChat.say(level, citizen, CitizenChat.line(rt.personality(citizen), "posted", need.count, need.itemName, need.id));
                }
            }
        }

        // 2. a crafter keeps its building's [Can Make] summary up to date
        if (work != null)
        {
            postCanMake(level, board, citizen, work, true);
        }

        // 2b. job-market signs this citizen carries: [Hiring] (Feature 2), [Seeking] (Feature 2), [Crew] (Feature 3);
        //     and any post that waited for it to come and put up a sign of its own
        rt.careers().hiring().arrivedAtBoard(level, citizen, board);
        rt.careers().arrivedAtBoard(level, citizen, board);
        rt.crews().arrivedAtBoard(level, citizen, board);
        final List<java.util.function.Consumer<ServerLevel>> later = pendingPosts.remove(SmartNpcData.citizenKey(colony.getID(), citizen.getId()));
        if (later != null)
        {
            later.forEach(p -> p.accept(level));
        }

        // 3. the colony journal: note what my hut already makes, copy my notes in; studying also means reading it
        rt.notes().takeStock(citizen, now, false);
        rt.notes().flush(citizen, now);
        rt.notes().visitLibrary(level, citizen, board, true, now);

        // 4. study: read everything closely
        studyBoard(level, colony, citizen, board, now);
    }

    public void postCanMake(final ServerLevel level, final BoardRecord board, final ICitizenData worker, final IBuilding building)
    {
        postCanMake(level, board, worker, building, false);
    }

    /** @param atBoard the worker is at the board, so it may put up a sign of its own */
    public void postCanMake(final ServerLevel level, final BoardRecord board, final ICitizenData worker, final IBuilding building, final boolean atBoard)
    {
        final List<ICraftingBuildingModule> modules = RecipeOptions.craftingModules(building);
        if (modules.isEmpty())
        {
            return;
        }
        int used = 0;
        int max = 0;
        for (final ICraftingBuildingModule m : modules)
        {
            final RecipeOptions.Capacity c = RecipeOptions.capacity(m, building.getColony());
            used += c.used();
            max += c.max();
        }
        BoardService.postCanMake(level, board, building.getColony().getID(), building.getPosition(),
            SignTexts.canMake(building.getBuildingDisplayName(), used, max, worker.getName()), rt.data(), atBoard ? worker : null);
    }

    /** Glance: learn what's printed (needs, FULL flags). Study additionally learns every building's recipe list. */
    public void glance(final IColony colony, final ICitizenData citizen, final BoardRecord board, final long now)
    {
        readBoard(colony, citizen, board, now, false);
    }

    private void studyBoard(final ServerLevel level, final IColony colony, final ICitizenData citizen, final BoardRecord board, final long now)
    {
        readBoard(colony, citizen, board, now, true);
    }

    private void readBoard(final IColony colony, final ICitizenData citizen, final BoardRecord board, final long now, final boolean study)
    {
        final Knowledge k = rt.knowledge();
        for (final Map.Entry<BlockPos, SignAssignment> e : board.assignments.entrySet())
        {
            final SignAssignment a = e.getValue();
            if (a.kind() == SignAssignment.Kind.NEED)
            {
                final NeedRecord n = rt.data().needs.get(a.needId());
                if (n != null && n.isActive())
                {
                    k.learnNeed(colony.getID(), citizen.getId(), n.id);
                }
            }
            else if (a.kind() == SignAssignment.Kind.PETITION)
            {
                rt.grievances().readPetition(citizen, a);
            }
            else if (colony.getWorld() instanceof ServerLevel level && (a.kind() == SignAssignment.Kind.HIRING
                || a.kind() == SignAssignment.Kind.SEEKING || a.kind() == SignAssignment.Kind.CREW))
            {
                switch (a.kind())
                {
                    case HIRING -> rt.careers().hiring().read(colony, level, citizen, a.needId());
                    case SEEKING -> rt.careers().readSeeking(citizen, a.needId());
                    default -> rt.crews().read(colony, level, citizen, a.building());
                }
            }
            else if (a.kind() == SignAssignment.Kind.CAN_MAKE)
            {
                final IBuilding b = colony.getServerBuildingManager().getBuilding(a.building());
                if (b == null)
                {
                    continue;
                }
                boolean full = true;
                for (final ICraftingBuildingModule m : RecipeOptions.craftingModules(b))
                {
                    full &= RecipeOptions.capacity(m, colony).full();
                }
                k.sawFull(colony.getID(), citizen.getId(), a.building(), full, now);
                if (study)
                {
                    k.studied(colony.getID(), citizen.getId(), a.building(), now);
                }
            }
        }
    }

    /** A traveler passing the board reads only what concerns it: [Crew] offers (Feature 3). */
    public void glanceTraveler(final IColony colony, final com.minecolonies.api.colony.IVisitorData traveler, final BoardRecord board)
    {
        if (!(colony.getWorld() instanceof ServerLevel level))
        {
            return;
        }
        for (final SignAssignment a : List.copyOf(board.assignments.values()))
        {
            if (a.kind() == SignAssignment.Kind.CREW)
            {
                rt.crews().travelerRead(colony, level, traveler, a.building());
            }
        }
    }

    public void clear()
    {
        visits.clear();
        lastStudy.clear();
    }
}
