package com.kenmunk.smarternpc.colony.career;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.board.SignTexts;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.SignAssignment;
import net.minecraft.world.level.block.entity.SignText;
import com.kenmunk.smarternpc.brain.Calling;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.colony.CitizenChat;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.colony.work.Jobs;
import com.kenmunk.smarternpc.data.CareerRecord;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.managers.interfaces.ICitizenManager;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.util.BuildingUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Hiring by fit (Feature 2). When a hut that may auto-hire has a free slot, a short window opens instead of letting
 * MineColonies give the slot to the first jobless adult in its list. Those who learn of the opening decide whether to
 * apply; at the window's end the hut picks by a rule. Nobody applied? The jobless adult who rates the job highest is
 * hired anyway, so the colony never loses a worker to this feature.
 * <p>
 * The mixin on {@code WorkerBuildingModule.onColonyTick} calls {@link #pick} instead of
 * {@code getJoblessCitizen()}: it holds the slot (returns null) while a window is open.
 */
public final class Hiring
{
    private static final int GLANCE = 24;
    private static boolean modChange;

    private static int nextWindowId = 1;

    public static final class Window
    {
        public final int id;
        public final int colonyId;
        public final BlockPos hut;
        public final String job;
        public final long opened;
        /** applicant id → career decision id */
        public final Map<Integer, Long> applicants = new LinkedHashMap<>();
        public final Set<Integer> knowers = new HashSet<>();
        /** Closed without anyone to hire: MineColonies may fill it its own way. */
        public boolean released;
        /** Who carries the [Hiring] sign to the board, where it went up, and when (0 = not yet). */
        public int posterId = -1;
        @Nullable
        public BlockPos signPos;
        public long postedTick;
        int shownApplicants = -1;

        Window(final int colonyId, final BlockPos hut, final String job, final long opened)
        {
            this.id = nextWindowId++;
            this.colonyId = colonyId;
            this.hut = hut;
            this.job = job;
            this.opened = opened;
        }

        /** The hiring clock runs from when the sign went up (or from the opening, without a board). */
        public long clockStart()
        {
            return postedTick > 0 ? postedTick : opened;
        }

        @Nullable
        public WorkerBuildingModule module(final IColony colony)
        {
            final IBuilding b = colony.getServerBuildingManager().getBuilding(hut);
            for (final WorkerBuildingModule m : Jobs.workerModules(b))
            {
                if (Jobs.jobPath(m).equals(job))
                {
                    return m;
                }
            }
            return null;
        }
    }

    private final SmartNpcRuntime rt;
    private final CareerService careers;
    private final Map<String, Window> windows = new LinkedHashMap<>();

    Hiring(final SmartNpcRuntime rt, final CareerService careers)
    {
        this.rt = rt;
        this.careers = careers;
    }

    /** Runs a job change the mod makes, so the job-change listener knows the player didn't do it. */
    public static void byMod(final Runnable r)
    {
        final boolean was = modChange;
        modChange = true;
        try
        {
            r.run();
        }
        finally
        {
            modChange = was;
        }
    }

    public static boolean modChanging()
    {
        return modChange;
    }

    private static String key(final int colony, final BlockPos pos, final String job)
    {
        return colony + "|" + pos.asLong() + "|" + job;
    }

    // ---- the mixin hook ----

    /**
     * Replaces {@code getJoblessCitizen()} in MineColonies' auto-hire. Returns null to hold the slot while a window is
     * open (MineColonies simply retries later), vanilla's choice when careers are off or the window was released.
     */
    @Nullable
    public static ICitizenData pick(final WorkerBuildingModule module, final IBuilding building, final ICitizenManager cm)
    {
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        if (rt == null || !CareerService.enabled() || Jobs.callingOf(module) == null)
        {
            return cm.getJoblessCitizen();
        }
        try
        {
            final Hiring h = rt.careers().hiring();
            final IColony colony = building.getColony();
            Window w = h.windows.get(key(colony.getID(), building.getPosition(), Jobs.jobPath(module)));
            if (w == null)
            {
                if (!h.hasCandidates(colony))
                {
                    return cm.getJoblessCitizen();
                }
                w = h.open(colony, building, module, colony.getWorld().getGameTime());
            }
            return w.released ? cm.getJoblessCitizen() : null;
        }
        catch (final RuntimeException e)
        {
            SmarterNpc.LOGGER.error("[smarternpc] Hiring hook failed; falling back to MineColonies' choice", e);
            return cm.getJoblessCitizen();
        }
    }

    // ---- every 100 ticks ----

    public void update(final IColony colony, final ServerLevel level)
    {
        final long now = level.getGameTime();
        final Set<String> live = new HashSet<>();
        for (final IBuilding b : colony.getServerBuildingManager().getBuildings().values())
        {
            for (final WorkerBuildingModule m : Jobs.workerModules(b))
            {
                if (Jobs.callingOf(m) == null)
                {
                    continue;
                }
                final String k = key(colony.getID(), b.getPosition(), Jobs.jobPath(m));
                if (m.isFull() || !BuildingUtils.canAutoHire(b, m.getHiringMode(), m.getJobEntry()))
                {
                    continue;
                }
                live.add(k);
                if (!windows.containsKey(k) && hasCandidates(colony))
                {
                    open(colony, b, m, now);
                }
            }
        }
        final Iterator<Map.Entry<String, Window>> it = windows.entrySet().iterator();
        final List<Window> closing = new ArrayList<>();
        while (it.hasNext())
        {
            final Map.Entry<String, Window> e = it.next();
            final Window w = e.getValue();
            if (w.colonyId != colony.getID())
            {
                continue;
            }
            if (!live.contains(e.getKey()))
            {
                takeDown(level, w);
                it.remove(); // filled (by the player or MineColonies), or no longer auto-hire
                continue;
            }
            if (w.released)
            {
                if (now - w.opened > 2L * Config.HIRING_WINDOW_TICKS.get())
                {
                    it.remove(); // try again later
                }
                continue;
            }
            spread(colony, level, w, now);
            refreshSign(level, colony, w);
            final long window = Config.HIRING_WINDOW_TICKS.get();
            // closes once the posted window has run, or (if the sign never made it to the board) after three windows
            if (now - w.clockStart() >= window && (w.postedTick > 0 || !hasBoard(colony, level) || now - w.opened >= 3 * window))
            {
                closing.add(w);
            }
        }
        closing.forEach(w -> close(colony, level, w));
        cleanupSigns(colony, level);
    }

    private Window open(final IColony colony, final IBuilding b, final WorkerBuildingModule m, final long now)
    {
        final Window w = new Window(colony.getID(), b.getPosition(), Jobs.jobPath(m), now);
        windows.put(key(colony.getID(), b.getPosition(), w.job), w);
        SmarterNpc.LOGGER.info("[smarternpc] Opening at the {} ({}): collecting applicants", Jobs.jobPath(m), b.getPosition().toShortString());
        if (colony.getWorld() instanceof ServerLevel level)
        {
            sendPoster(colony, level, w, m, now);
        }
        return w;
    }

    private boolean hasBoard(final IColony colony, final ServerLevel level)
    {
        return !BoardService.boardsOf(rt.data(), colony.getID(), BoardService.dim(level)).isEmpty();
    }

    /** The hut's remaining worker carries the [Hiring] sign to the board; failing that, whoever is nearest the hut. */
    private void sendPoster(final IColony colony, final ServerLevel level, final Window w, final WorkerBuildingModule m, final long now)
    {
        final BoardRecord board = BoardService.nearestBoard(rt.data(), colony.getID(), BoardService.dim(level), w.hut);
        if (board == null)
        {
            return;
        }
        ICitizenData poster = null;
        for (final ICitizenData c : m.getAssignedCitizen())
        {
            if (c.getEntity().isPresent())
            {
                poster = c;
                break;
            }
        }
        if (poster == null)
        {
            double best = Double.MAX_VALUE;
            for (final ICitizenData c : colony.getCitizenManager().getCitizens())
            {
                if (!c.isChild() && c.getEntity().isPresent() && !rt.visits().hasVisit(c))
                {
                    final double d = c.getEntity().get().blockPosition().distSqr(w.hut);
                    if (d < best)
                    {
                        best = d;
                        poster = c;
                    }
                }
            }
        }
        if (poster != null)
        {
            w.posterId = poster.getId();
            w.knowers.add(poster.getId());
            rt.visits().request(poster, com.kenmunk.smarternpc.colony.VisitService.Purpose.POST, board, now);
        }
    }

    /** At the board: the poster puts up the [Hiring] sign (a sign of its own if the board is full) and tells those around. */
    public void arrivedAtBoard(final ServerLevel level, final ICitizenData citizen, final BoardRecord board)
    {
        for (final Window w : windows.values())
        {
            if (w.colonyId != citizen.getColony().getID() || w.posterId != citizen.getId() || w.signPos != null || w.released)
            {
                continue;
            }
            final BlockPos pos = BoardService.post(level, board, SignAssignment.hiring(w.colonyId, w.id, w.hut), sign(citizen.getColony(), w),
                rt.data(), citizen);
            if (pos == null)
            {
                continue;
            }
            w.signPos = pos;
            w.postedTick = level.getGameTime();
            w.shownApplicants = w.applicants.size();
            CitizenChat.say(level, citizen, CitizenChat.line(rt.personality(citizen), "career.posted_hiring", w.job));
            for (final ICitizenData listener : CitizenChat.listeners(citizen, citizen.getColony().getCitizenManager().getCitizens()))
            {
                hear(citizen.getColony(), level, listener, w);
            }
        }
    }

    /** A colonist read a [Hiring] sign. */
    public void read(final IColony colony, final ServerLevel level, final ICitizenData reader, final int windowId)
    {
        for (final Window w : windows.values())
        {
            if (w.id == windowId && w.colonyId == colony.getID() && !w.released)
            {
                hear(colony, level, reader, w);
            }
        }
    }

    private void hear(final IColony colony, final ServerLevel level, final ICitizenData c, final Window w)
    {
        if (c.isChild() || !w.knowers.add(c.getId()))
        {
            return;
        }
        if (c.getWorkBuilding() == null || careers.record(c).stage >= 1)
        {
            careers.considerOpening(colony, level, c, w);
        }
    }

    private static SignText sign(final IColony colony, final Window w)
    {
        final IBuilding b = colony.getServerBuildingManager().getBuilding(w.hut);
        return SignTexts.hiring(b == null ? w.job : b.getBuildingDisplayName(), w.job, w.applicants.size());
    }

    private void refreshSign(final ServerLevel level, final IColony colony, final Window w)
    {
        if (w.signPos == null)
        {
            return;
        }
        if (BoardService.find(rt.data(), SignAssignment.hiring(w.colonyId, w.id, w.hut)) == null)
        {
            // the sign was broken or overwritten: it goes back up on the next board visit
            w.signPos = null;
            final WorkerBuildingModule m = w.module(colony);
            if (m != null)
            {
                sendPoster(colony, level, w, m, level.getGameTime());
            }
            return;
        }
        if (w.shownApplicants != w.applicants.size())
        {
            w.shownApplicants = w.applicants.size();
            BoardService.rewrite(level, w.signPos, sign(colony, w));
        }
    }

    private void takeDown(final ServerLevel level, final Window w)
    {
        final BlockPos pos = BoardService.find(rt.data(), SignAssignment.hiring(w.colonyId, w.id, w.hut));
        if (pos != null)
        {
            BoardService.clearSlot(level, rt.data(), pos);
        }
        w.signPos = null;
    }

    /** [Hiring] signs for windows that no longer exist (filled, or left over from before a restart) come down. */
    private void cleanupSigns(final IColony colony, final ServerLevel level)
    {
        for (final Map.Entry<BlockPos, SignAssignment> e : BoardService.all(rt.data(), colony.getID(), SignAssignment.Kind.HIRING).entrySet())
        {
            boolean live = false;
            for (final Window w : windows.values())
            {
                live |= w.id == e.getValue().needId() && !w.released;
            }
            if (!live)
            {
                BoardService.clearSlot(level, rt.data(), e.getKey());
            }
        }
    }

    /** There is someone the window could go to: a jobless adult, or a worker who is looking. */
    private boolean hasCandidates(final IColony colony)
    {
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            if (Jobs.jobless(c) || (c.getWorkBuilding() != null && careers.record(c).stage >= 2))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * No telepathy: the hut's apprentices and passers-by know at once. Everyone else reads the [Hiring] sign (see
     * {@link #read}), or, in a colony without a board, hears by word of mouth after half the window.
     */
    private void spread(final IColony colony, final ServerLevel level, final Window w, final long now)
    {
        final boolean wordOfMouth = !hasBoard(colony, level) && now - w.opened >= Config.HIRING_WINDOW_TICKS.get() / 2;
        final double r2 = (double) GLANCE * GLANCE;
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            if (c.isChild() || w.knowers.contains(c.getId()))
            {
                continue;
            }
            final CareerRecord r = careers.record(c);
            boolean knows = wordOfMouth;
            if (!knows && r.role == CareerRecord.Role.APPRENTICE)
            {
                final ICitizenData master = colony.getCitizenManager().getCivilian(r.masterId);
                knows = master != null && master.getWorkBuilding() != null && master.getWorkBuilding().getPosition().equals(w.hut);
            }
            if (!knows && c.getEntity().isPresent())
            {
                knows = c.getEntity().get().blockPosition().distSqr(w.hut) <= r2;
            }
            if (knows)
            {
                hear(colony, level, c, w);
            }
        }
    }

    private void close(final IColony colony, final ServerLevel level, final Window w)
    {
        final WorkerBuildingModule m = w.module(colony);
        if (m == null || m.isFull())
        {
            takeDown(level, w);
            windows.remove(key(w.colonyId, w.hut, w.job));
            return;
        }
        final long now = level.getGameTime();
        final Calling calling = Jobs.callingOf(m);
        ICitizenData best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (final int id : w.applicants.keySet())
        {
            final ICitizenData c = colony.getCitizenManager().getCivilian(id);
            if (c == null || c.isChild() || (c.getWorkBuilding() != null && c.getWorkBuilding().getPosition().equals(w.hut)))
            {
                continue;
            }
            final CareerRecord r = careers.record(c);
            final double pref = careers.rate(colony, c, m, false, 0.5, now);
            final double apt = Jobs.aptitude(c, m.getPrimarySkill(), m.getSecondarySkill(), Jobs.adults(colony));
            final double trained = calling != null && r.daysAt[calling.ordinal()] > 0 ? 1 : 0;
            boolean succession = false;
            if (r.role == CareerRecord.Role.APPRENTICE)
            {
                final ICitizenData master = colony.getCitizenManager().getCivilian(r.masterId);
                succession = master != null && master.getWorkBuilding() != null && master.getWorkBuilding().getPosition().equals(w.hut);
            }
            final boolean promised = r.promiseUntil > now && r.calling() == calling;
            final double score = 0.4 * pref + 0.4 * apt + 0.2 * trained + (succession ? 0.15 : 0) + (promised ? 0.1 : 0);
            if (score > bestScore)
            {
                bestScore = score;
                best = c;
            }
        }
        long decision = -1;
        if (best != null)
        {
            decision = w.applicants.getOrDefault(best.getId(), -1L);
        }
        else
        {
            // nobody applied: the jobless adult who rates the job highest takes it, reluctantly
            for (final ICitizenData c : colony.getCitizenManager().getCitizens())
            {
                if (!Jobs.jobless(c) || (rt.militia() != null && rt.militia().serving(c)))
                {
                    continue;
                }
                final double score = careers.rate(colony, c, m, false, 0.5, now);
                if (score > bestScore)
                {
                    bestScore = score;
                    best = c;
                }
            }
        }
        takeDown(level, w);
        if (best == null)
        {
            w.released = true;
            return;
        }
        hire(colony, level, w, m, best, decision, now);
    }

    private void hire(final IColony colony, final ServerLevel level, final Window w, final WorkerBuildingModule m, final ICitizenData c,
        final long decision, final long now)
    {
        final WorkerBuildingModule old = Jobs.moduleOf(c);
        final boolean[] ok = {false};
        byMod(() -> {
            if (old != null)
            {
                old.removeCitizen(c);
            }
            ok[0] = m.assignCitizen(c);
        });
        windows.remove(key(w.colonyId, w.hut, w.job));
        if (!ok[0])
        {
            SmarterNpc.LOGGER.warn("[smarternpc] Could not hire {} at the {}", c.getName(), w.job);
            return;
        }
        final CareerRecord r = careers.record(c);
        r.placedDecision = decision;
        r.placedTick = now;
        if (decision >= 0)
        {
            rt.data().careerBrain.ledger().addFeedback(decision, FeedbackSource.OUTCOME, 0.3);
        }
        for (final int loser : w.applicants.keySet())
        {
            if (loser != c.getId())
            {
                rt.data().relationships.add(colony.getID(), loser, c.getId(), -0.02, CareerService.day(level));
            }
        }
        final IBuilding b = colony.getServerBuildingManager().getBuilding(w.hut);
        final Component hut = b == null ? Component.literal(w.job) : Component.translatable(b.getBuildingDisplayName());
        CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), decision >= 0 ? "career.hired" : "career.reluctant", hut)
            .append(decision >= 0 ? CareerService.feedback("career", decision) : Component.empty()));
        SmarterNpc.LOGGER.info("[smarternpc] {} hired at the {} ({} applicant(s){})", c.getName(), w.job, w.applicants.size(),
            decision >= 0 ? "" : ", reluctant hire");
        rt.data().setDirty();
    }

    public void apply(final Window w, final ICitizenData c, final long decisionId)
    {
        w.applicants.put(c.getId(), decisionId);
    }

    public List<Window> knownBy(final IColony colony, final ICitizenData c)
    {
        final List<Window> out = new ArrayList<>();
        for (final Window w : windows.values())
        {
            if (w.colonyId == colony.getID() && !w.released && w.knowers.contains(c.getId()) && !w.applicants.containsKey(c.getId()))
            {
                out.add(w);
            }
        }
        return out;
    }

    public int openCount(final IColony colony)
    {
        int n = 0;
        for (final Window w : windows.values())
        {
            if (w.colonyId == colony.getID() && !w.released)
            {
                n++;
            }
        }
        return n;
    }

    public List<Window> windows(final int colonyId)
    {
        final List<Window> out = new ArrayList<>();
        for (final Window w : windows.values())
        {
            if (w.colonyId == colonyId)
            {
                out.add(w);
            }
        }
        return out;
    }
}
