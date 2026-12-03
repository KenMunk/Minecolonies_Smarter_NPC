package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.NoteRecord;
import com.kenmunk.smarternpc.notes.NoteService;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.colony.requestsystem.token.StandardToken;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Server-lifetime state and the per-colony tick loop:
 * <ol>
 *   <li>find requests nobody in the colony can fill (assigned to the player) and turn them into needs</li>
 *   <li>spread needs by chat (talk range) and the board (posting, glancing, studying)</li>
 *   <li>let the requester, then helpers who heard about the need, decide LEARN vs DEFER for their own building</li>
 *   <li>watch the request system for outcomes and turn them into rewards</li>
 * </ol>
 */
public final class SmartNpcRuntime
{
    private static SmartNpcRuntime instance;

    private static final Set<RequestState> DONE_STATES = EnumSet.of(RequestState.RESOLVED, RequestState.FOLLOWUP_IN_PROGRESS,
        RequestState.COMPLETED, RequestState.RECEIVED, RequestState.FINALIZING, RequestState.OVERRULED);
    private static final Set<RequestState> FAILED_STATES = EnumSet.of(RequestState.CANCELLED, RequestState.FAILED);
    private static final int MAX_DECISIONS_PER_SCAN = 4;
    private static final long REANNOUNCE_TICKS = 6000;
    private static final long WIPE_DONE_AFTER = 1200;
    private static final long FORGET_NEED_AFTER = 72000;

    private final MinecraftServer server;
    private final SmartNpcData data;
    private final Knowledge knowledge = new Knowledge();
    private final VisitService visits;
    private final NoteService notes;
    private final Enforcement enforcement;
    private final RecipeReview recipeReview;
    private final GrievanceService grievances;
    private final ProtestService protests;
    private final com.kenmunk.smarternpc.colony.career.CareerService careers;
    private final com.kenmunk.smarternpc.colony.crew.CrewService crews;
    private final com.kenmunk.smarternpc.colony.militia.MilitiaService militia;
    private final Map<UUID, Personality> personalities = new HashMap<>();
    private long ticks;

    private SmartNpcRuntime(final MinecraftServer server)
    {
        this.server = server;
        this.data = SmartNpcData.get(server);
        this.visits = new VisitService(this);
        this.notes = new NoteService(this);
        this.enforcement = new Enforcement(this);
        this.recipeReview = new RecipeReview(this);
        this.grievances = new GrievanceService(this);
        this.protests = new ProtestService(this);
        this.careers = new com.kenmunk.smarternpc.colony.career.CareerService(this);
        this.crews = new com.kenmunk.smarternpc.colony.crew.CrewService(this);
        this.militia = new com.kenmunk.smarternpc.colony.militia.MilitiaService(this);
    }

    public com.kenmunk.smarternpc.colony.career.CareerService careers()
    {
        return careers;
    }

    public com.kenmunk.smarternpc.colony.crew.CrewService crews()
    {
        return crews;
    }

    public com.kenmunk.smarternpc.colony.militia.MilitiaService militia()
    {
        return militia;
    }

    private static boolean subscribed;

    public static void start(final MinecraftServer server)
    {
        if (!subscribed)
        {
            subscribed = true;
            // a job change the mod didn't make: the player (hut GUI) or MineColonies' own auto-hire
            com.minecolonies.api.IMinecoloniesAPI.getInstance().getEventBus().subscribe(
                com.minecolonies.api.eventbus.events.colony.citizens.CitizenJobChangedModEvent.class, e -> {
                    final SmartNpcRuntime rt = instance;
                    if (rt != null && !com.kenmunk.smarternpc.colony.career.Hiring.modChanging() && e.getCitizen() instanceof ICitizenData cd)
                    {
                        rt.careers.changedByOthers(cd);
                    }
                });
        }
        instance = new SmartNpcRuntime(server);
        instance.data.session++;
        instance.data.setDirty();
        SmarterNpc.LOGGER.info("[smarternpc] Brain loaded: {}", instance.data.brain.describe());
        SmarterNpc.LOGGER.info("[smarternpc] Brain loaded: {} (session {})", instance.data.grievanceBrain.describe(), instance.data.session);
        SmarterNpc.LOGGER.info("[smarternpc] Brain loaded: {}", instance.data.careerBrain.describe());
        SmarterNpc.LOGGER.info("[smarternpc] Brain loaded: {}", instance.data.crewBrain.describe());
        SmarterNpc.LOGGER.info("[smarternpc] Brain loaded: {}", instance.data.musterBrain.describe());
    }

    public static void stop()
    {
        instance = null;
    }

    /** Before the world is saved for the last time: send protest crowds home so their hands are restored. */
    public static void stopping()
    {
        if (instance != null && instance.server.overworld() != null)
        {
            try
            {
                instance.militia.standDownAll("server stopping");
            }
            catch (final RuntimeException e)
            {
                SmarterNpc.LOGGER.error("[smarternpc] Could not stand the militia down", e);
            }
            // nobody protests while the world is closed: send crowds home so their hands are restored before saving
            for (final IColony colony : IColonyManager.getInstance().getAllColonies())
            {
                if (colony.getWorld() instanceof ServerLevel level)
                {
                    for (final var g : instance.data.grievances.values())
                    {
                        if (g.colonyId == colony.getID() && instance.protests.isProtest(g.id))
                        {
                            instance.protests.end(level, g.id, "server stopping");
                            g.stage = com.kenmunk.smarternpc.data.Grievance.Stage.PETITION;
                        }
                    }
                }
            }
            instance.data.setDirty();
        }
    }

    @Nullable
    public static SmartNpcRuntime get()
    {
        return instance;
    }

    public SmartNpcData data()
    {
        return data;
    }

    public Knowledge knowledge()
    {
        return knowledge;
    }

    public VisitService visits()
    {
        return visits;
    }

    public NoteService notes()
    {
        return notes;
    }

    public MinecraftServer server()
    {
        return server;
    }

    /** The citizen's fixed traits, warmed by how appreciated it feels (see {@link Thanks}). */
    public Personality personality(final ICitizenData citizen)
    {
        final Personality base = personalities.computeIfAbsent(citizen.getUUID(), Personality::of);
        final var g = data.goodwill.get(com.kenmunk.smarternpc.data.SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId()));
        return g == null ? base : base.warmedBy(g.current(server.overworld().getGameTime()));
    }

    public Enforcement enforcement()
    {
        return enforcement;
    }

    public RecipeReview recipeReview()
    {
        return recipeReview;
    }

    public GrievanceService grievances()
    {
        return grievances;
    }

    public ProtestService protests()
    {
        return protests;
    }

    // ---- tick loop ----

    public void tick()
    {
        if (!Config.ENABLED.get())
        {
            return;
        }
        ticks++;
        final int scanEvery = Config.SCAN_INTERVAL_TICKS.get();
        final int boardEvery = Config.BOARD_SCAN_INTERVAL_TICKS.get();
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            if (!(colony.getWorld() instanceof ServerLevel level))
            {
                continue;
            }
            final long phase = ticks + colony.getID() * 7L; // stagger colonies
            try
            {
                if (phase % boardEvery == 0 || ticks == 40)
                {
                    BoardService.scan(level, colony.getID(), colony.getCenter(), data, level.getGameTime());
                    refreshCanMakeSigns(level, colony);
                }
                if (phase % scanEvery == 0)
                {
                    scanColony(colony, level);
                }
                if (phase % 100 == 0)
                {
                    glanceCycle(colony, level);
                    enforcement.patrol(colony, level);
                    recipeReview.observe(colony, level.getGameTime());
                    recipeReview.reviewAll(colony, level);
                    protests.update(colony, level);
                    careers.observe(colony, level);
                    crews.update(colony, level);
                }
                if (phase % 20 == 0)
                {
                    militia.update(colony, level);
                }
            }
            catch (final RuntimeException e)
            {
                SmarterNpc.LOGGER.error("[smarternpc] Error while processing colony {}", colony.getID(), e);
            }
        }
        if (ticks % 1200 == 0)
        {
            maintainBrain();
        }
    }

    private void maintainBrain()
    {
        final long now = server.overworld().getGameTime();
        final int closed = data.brain.expireAndLearn(now);
        data.grievanceBrain.expireAndLearn(now);
        data.grievanceBrain.rehearse();
        data.careerBrain.expireAndLearn(now);
        data.careerBrain.rehearse();
        data.crewBrain.expireAndLearn(now);
        data.crewBrain.rehearse();
        data.musterBrain.expireAndLearn(now);
        data.musterBrain.rehearse();
        for (final DecisionRecord d : data.decisions.values())
        {
            if (!d.closed && !data.brain.ledger().isOpen(d.id))
            {
                d.closed = true;
            }
        }
        data.brain.rehearse();
        if (closed > 0)
        {
            SmarterNpc.LOGGER.info("[smarternpc] {} decisions timed out and were learned from. {}", closed, data.brain.describe());
        }
        data.setDirty();
    }

    // ---- needs ----

    /** Forces a full scan of every colony now (for /smartnpc scan). */
    public void scanAllNow()
    {
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            if (colony.getWorld() instanceof ServerLevel level)
            {
                BoardService.scan(level, colony.getID(), colony.getCenter(), data, level.getGameTime());
                refreshCanMakeSigns(level, colony);
                scanColony(colony, level);
                glanceCycle(colony, level);
            }
        }
    }

    private void scanColony(final IColony colony, final ServerLevel level)
    {
        final long now = level.getGameTime();
        final IRequestManager rm = colony.getRequestManager();
        if (rm == null)
        {
            return;
        }
        final Set<UUID> atPlayer = new HashSet<>();
        final Map<UUID, IRequest<?>> requests = new HashMap<>();
        for (final IToken<?> token : rm.getPlayerResolver().getAllAssignedRequests())
        {
            if (!(token.getIdentifier() instanceof UUID id))
            {
                continue;
            }
            final IRequest<?> request = request(rm, token);
            if (request != null && request.getRequest() instanceof IDeliverable)
            {
                atPlayer.add(id);
                requests.put(id, request);
            }
        }

        // 1. new needs
        for (final Map.Entry<UUID, IRequest<?>> e : requests.entrySet())
        {
            if (findNeed(colony.getID(), e.getKey()) == null)
            {
                createNeed(colony, level, e.getKey(), e.getValue(), now);
            }
        }

        // 2. outcomes of tracked needs
        for (final NeedRecord need : List.copyOf(data.needs.values()))
        {
            if (need.colonyId != colony.getID() || !need.isActive())
            {
                continue;
            }
            final IRequest<?> request = requests.containsKey(need.requestId) ? requests.get(need.requestId)
                : request(rm, new StandardToken(need.requestId));
            if (request == null || DONE_STATES.contains(request.getState()))
            {
                final boolean byPlayer = need.atPlayer || (request != null && request.getState() == RequestState.OVERRULED);
                finishNeed(colony, level, need, true, !byPlayer, now);
            }
            else if (FAILED_STATES.contains(request.getState()))
            {
                finishNeed(colony, level, need, false, false, now);
            }
            else
            {
                final boolean nowAtPlayer = atPlayer.contains(need.requestId);
                if (need.atPlayer != nowAtPlayer)
                {
                    need.atPlayer = nowAtPlayer;
                    data.setDirty();
                }
                DecisionService.checkStaleLearns(this, level, need, now);
            }
        }

        // 3. crafters note the recipes their hut already knows; then colonists with unwritten notes write them down
        //    (or ask for a book and quill)
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            notes.takeStock(c, now, false);
        }
        final Set<Integer> authors = new HashSet<>();
        for (final NoteRecord n : data.notes.values())
        {
            if (!n.written && n.colonyId == colony.getID())
            {
                authors.add(n.authorId);
            }
        }
        for (final int authorId : authors)
        {
            final ICitizenData author = colony.getCitizenManager().getCivilian(authorId);
            if (author != null)
            {
                notes.flush(author, now);
            }
        }

        // 4. decisions, re-announcements, posting
        decideAndSpread(colony, level, requests, now);

        // 5. shared unmet needs: councils, petitions, protests
        grievances.update(colony, level);

        // 6. housekeeping
        cleanupNeeds(colony, level, now);
    }

    @Nullable
    private static IRequest<?> request(final IRequestManager rm, final IToken<?> token)
    {
        try
        {
            return rm.getRequestForToken(token);
        }
        catch (final RuntimeException e)
        {
            return null;
        }
    }

    @Nullable
    private NeedRecord findNeed(final int colonyId, final UUID requestId)
    {
        for (final NeedRecord n : data.needs.values())
        {
            if (n.colonyId == colonyId && n.requestId.equals(requestId))
            {
                return n;
            }
        }
        return null;
    }

    private void createNeed(final IColony colony, final ServerLevel level, final UUID requestId, final IRequest<?> request, final long now)
    {
        final IDeliverable deliverable = (IDeliverable) request.getRequest();
        final ItemStack shown = request.getDisplayStacks().stream().filter(s -> !s.isEmpty()).findFirst().orElse(deliverable.getResult());
        final String itemName = shown == null || shown.isEmpty() ? request.getShortDisplayString().getString() : shown.getHoverName().getString();
        final BlockPos pos = request.getRequester().getLocation().getInDimensionLocation();
        final IBuilding building = colony.getServerBuildingManager().getBuilding(pos);
        ICitizenData requester = null;
        if (building != null)
        {
            final Optional<ICitizenData> c = building.getCitizenForRequest(request.getId());
            requester = c.orElseGet(() -> building.getAllAssignedCitizen().stream().findFirst().orElse(null));
        }
        final String requesterName = requester != null ? requester.getName()
            : building != null ? Component.translatable(building.getBuildingDisplayName()).getString() : "Colony";

        final NeedRecord need = new NeedRecord(data.nextNeedId++, colony.getID(), requestId, itemName, Math.max(1, deliverable.getCount()),
            building != null ? building.getPosition() : pos, requester != null ? requester.getId() : -1, requesterName, now);
        if (shown != null && !shown.isEmpty())
        {
            need.itemId = NoteService.itemId(shown);
        }
        data.needs.put(need.id, need);
        data.setDirty();
        SmarterNpc.LOGGER.info("[smarternpc] New need #{}: {}x {} for {} (nobody in colony {} can fill it)",
            need.id, need.count, need.itemName, requesterName, colony.getID());
        if (requester != null)
        {
            knowledge.learnNeed(colony.getID(), requester.getId(), need.id);
            announce(colony, level, need, requester, now);
        }
    }

    /** The requester asks around: everyone in talk range learns of the need; a nearby crafter is asked by name. */
    private void announce(final IColony colony, final ServerLevel level, final NeedRecord need, final ICitizenData requester, final long now)
    {
        need.lastAnnouncedTick = now;
        final List<ICitizenData> listeners = CitizenChat.listeners(requester, colony.getCitizenManager().getCitizens());
        if (listeners.isEmpty())
        {
            return;
        }
        ICitizenData addressee = null;
        double best = Double.MAX_VALUE;
        final Optional<AbstractEntityCitizen> me = requester.getEntity();
        for (final ICitizenData c : listeners)
        {
            knowledge.learnNeed(colony.getID(), c.getId(), need.id);
            final IBuilding work = c.getWorkBuilding();
            if (work == null || RecipeOptions.craftingModules(work).isEmpty() || work.getPosition().equals(need.requesterBuilding)
                || knowledge.believesFull(colony.getID(), requester.getId(), work.getPosition()))
            {
                continue;
            }
            final double d = me.isPresent() && c.getEntity().isPresent() ? c.getEntity().get().distanceToSqr(me.get()) : Double.MAX_VALUE - 1;
            if (d < best)
            {
                best = d;
                addressee = c;
            }
        }
        final Personality p = personality(requester);
        final Component building = Component.translatable(colony.getServerBuildingManager().getBuilding(need.requesterBuilding) != null
            ? colony.getServerBuildingManager().getBuilding(need.requesterBuilding).getBuildingDisplayName() : "Colony");
        if (addressee != null)
        {
            CitizenChat.say(level, requester, CitizenChat.line(p, "ask", addressee.getName(), need.count, need.itemName, building));
        }
        else
        {
            CitizenChat.say(level, requester, CitizenChat.line(p, "broadcast", need.count, need.itemName, building));
        }
        // someone who has notes about this item speaks up, and everyone in earshot learns the note
        for (final ICitizenData c : listeners)
        {
            final NoteRecord share = notes.noteToShare(c, need.itemId);
            if (share != null)
            {
                final List<ICitizenData> audience = new ArrayList<>(CitizenChat.listeners(c, colony.getCitizenManager().getCitizens()));
                notes.mention(level, c, share, audience);
                break;
            }
        }
    }

    private void decideAndSpread(final IColony colony, final ServerLevel level, final Map<UUID, IRequest<?>> requests, final long now)
    {
        Stock stock = null;
        int decisions = 0;
        final List<ICitizenData> citizens = colony.getCitizenManager().getCitizens();
        final BoardRecord anyBoard = BoardService.boardsOf(data, colony.getID(), BoardService.dim(level)).stream().findFirst().orElse(null);

        for (final NeedRecord need : List.copyOf(data.needs.values()))
        {
            if (need.colonyId != colony.getID() || need.state != NeedRecord.State.OPEN || !need.atPlayer)
            {
                continue;
            }
            final IRequest<?> request = requests.get(need.requestId);
            if (request == null || !(request.getRequest() instanceof IDeliverable deliverable))
            {
                continue;
            }
            final ICitizenData requester = need.requesterCitizenId >= 0 ? colony.getCitizenManager().getCivilian(need.requesterCitizenId) : null;

            // post it on the board (the requester walks there)
            if (requester != null && need.signPos == null && anyBoard != null && now - need.lastPostRequestTick > REANNOUNCE_TICKS)
            {
                need.lastPostRequestTick = now;
                final BoardRecord board = requester.getEntity().map(e -> BoardService.nearestBoard(data, colony.getID(), BoardService.dim(level), e.blockPosition()))
                    .orElse(anyBoard);
                visits.request(requester, VisitService.Purpose.POST, board, now);
            }
            // ask around again now and then
            if (requester != null && now - need.lastAnnouncedTick > REANNOUNCE_TICKS)
            {
                announce(colony, level, need, requester, now);
            }

            // the requester first decides for its own building, then helpers who know of the need
            final List<ICitizenData> deciders = new ArrayList<>();
            if (requester != null)
            {
                deciders.add(requester);
            }
            for (final ICitizenData c : citizens)
            {
                if (requester == null || c.getId() != requester.getId())
                {
                    deciders.add(c);
                }
            }
            for (final ICitizenData c : deciders)
            {
                if (decisions >= MAX_DECISIONS_PER_SCAN || need.state != NeedRecord.State.OPEN)
                {
                    break;
                }
                final IBuilding work = c.getWorkBuilding();
                if (work == null || RecipeOptions.craftingModules(work).isEmpty())
                {
                    continue;
                }
                final boolean helper = !work.getPosition().equals(need.requesterBuilding);
                if (helper && !knowledge.knowsNeed(colony.getID(), c.getId(), need.id))
                {
                    continue; // never heard of it: no telepathy
                }
                if (!knowledge.markConsidered(need.id, colony.getID(), c.getId()) || alreadyDecided(need, c))
                {
                    continue;
                }
                if (stock == null)
                {
                    stock = new Stock(colony);
                }
                DecisionService.decide(this, colony, level, need, deliverable, c, helper, stock);
                decisions++;
            }
        }
    }

    private boolean alreadyDecided(final NeedRecord need, final ICitizenData c)
    {
        for (final DecisionRecord d : data.decisions.values())
        {
            if (d.needId == need.id && d.colonyId == need.colonyId && d.citizenId == c.getId())
            {
                return true;
            }
        }
        return false;
    }

    private void finishNeed(final IColony colony, final ServerLevel level, final NeedRecord need, final boolean done,
        final boolean filledByColony, final long now)
    {
        need.state = done ? NeedRecord.State.DONE : NeedRecord.State.FAILED;
        need.stateTick = now;
        BoardService.refreshNeedSign(level, need, now);
        DecisionService.onNeedFinished(this, colony, level, need, done, filledByColony);
        SmarterNpc.LOGGER.info("[smarternpc] Need #{} ({}x {}) {} {}", need.id, need.count, need.itemName,
            done ? "filled" : "closed", done ? (filledByColony ? "by the colony" : "by the player") : "");
        data.setDirty();
    }

    private void cleanupNeeds(final IColony colony, final ServerLevel level, final long now)
    {
        final Iterator<NeedRecord> it = data.needs.values().iterator();
        while (it.hasNext())
        {
            final NeedRecord n = it.next();
            if (n.colonyId != colony.getID() || n.isActive())
            {
                continue;
            }
            if (n.signPos != null && now - n.stateTick > WIPE_DONE_AFTER)
            {
                BoardService.clearSlot(level, data, n.signPos);
                n.signPos = null;
            }
            final boolean openDecisions = data.decisions.values().stream().anyMatch(d -> d.needId == n.id && !d.closed);
            if (n.signPos == null && !openDecisions && now - n.stateTick > FORGET_NEED_AFTER)
            {
                knowledge.forgetNeed(n.id);
                it.remove();
                data.setDirty();
            }
        }
        data.decisions.values().removeIf(d -> d.closed && now - d.openedTick > FORGET_NEED_AFTER * 2);
    }

    // ---- board reading ----

    private void glanceCycle(final IColony colony, final ServerLevel level)
    {
        final List<BoardRecord> boards = BoardService.boardsOf(data, colony.getID(), BoardService.dim(level));
        if (boards.isEmpty())
        {
            return;
        }
        final long now = level.getGameTime();
        final double r2 = (double) Config.GLANCE_RANGE.get() * Config.GLANCE_RANGE.get();
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            final Optional<AbstractEntityCitizen> e = c.getEntity();
            if (e.isEmpty())
            {
                continue;
            }
            BoardRecord nearest = null;
            double bestD = Double.MAX_VALUE;
            for (final BoardRecord b : boards)
            {
                final double d = e.get().blockPosition().distSqr(b.anchor);
                if (d <= r2)
                {
                    visits.glance(colony, c, b, now);
                }
                if (d < bestD)
                {
                    bestD = d;
                    nearest = b;
                }
            }
            if (nearest != null)
            {
                visits.maybeStudy(c, nearest, now);
            }
        }
        // travelers wandering past a board read what concerns them ([Crew] offers)
        for (final com.minecolonies.api.colony.ICivilianData v : colony.getVisitorManager().getCivilianDataMap().values())
        {
            if (!(v instanceof com.minecolonies.api.colony.IVisitorData traveler) || traveler.getEntity().isEmpty())
            {
                continue;
            }
            for (final BoardRecord b : boards)
            {
                if (traveler.getEntity().get().blockPosition().distSqr(b.anchor) <= r2)
                {
                    visits.glanceTraveler(colony, traveler, b);
                }
            }
        }
    }

    /** Keeps existing [Can Make] signs current (new recipes, upgrades). New ones are posted by visiting crafters. */
    private void refreshCanMakeSigns(final ServerLevel level, final IColony colony)
    {
        for (final BoardRecord b : BoardService.boardsOf(data, colony.getID(), BoardService.dim(level)))
        {
            for (final var e : List.copyOf(b.assignments.entrySet()))
            {
                if (e.getValue().kind() != com.kenmunk.smarternpc.data.SignAssignment.Kind.CAN_MAKE)
                {
                    continue;
                }
                final IBuilding building = colony.getServerBuildingManager().getBuilding(e.getValue().building());
                if (building == null)
                {
                    BoardService.clearSlot(level, data, e.getKey());
                    continue;
                }
                final ICitizenData worker = building.getAllAssignedCitizen().stream().findFirst().orElse(null);
                if (worker != null)
                {
                    visits.postCanMake(level, b, worker, building);
                }
            }
        }
    }
}
