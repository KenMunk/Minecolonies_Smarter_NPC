package com.kenmunk.smarternpc.colony.career;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.brain.Calling;
import com.kenmunk.smarternpc.brain.Candidate;
import com.kenmunk.smarternpc.brain.CandidateScorer;
import com.kenmunk.smarternpc.brain.CareerFeatures;
import com.kenmunk.smarternpc.brain.CareerFeatures.Option;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.brain.Makeup;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.brain.PreferenceNet;
import com.kenmunk.smarternpc.brain.Pricing;
import com.kenmunk.smarternpc.brain.Satisfaction;
import com.kenmunk.smarternpc.brain.WorkDay;
import com.kenmunk.smarternpc.colony.CitizenChat;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.colony.work.Jobs;
import com.kenmunk.smarternpc.colony.work.RecruitItems;
import com.kenmunk.smarternpc.data.CareerRecord;
import com.kenmunk.smarternpc.data.CareerRecord.Role;
import com.kenmunk.smarternpc.data.Goodwill;
import com.kenmunk.smarternpc.data.Relationships;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.entity.ai.JobStatus;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.entity.citizen.happiness.IHappinessModifier;
import com.minecolonies.api.entity.citizen.happiness.ITimeBasedHappinessModifier;
import com.minecolonies.api.util.InventoryUtils;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.util.BuildingUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.wrapper.InvWrapper;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;

/**
 * Feature 2: callings and apprenticeship. Keeps each citizen's career record and personal preference network, runs the
 * daily cycle at dawn (felt satisfaction, learning, stored preferences, reviews), and lets citizens apprentice, apply,
 * complain, and give notice. Hiring by fit lives in {@link Hiring}; the apprentice's day in {@link CareerAI}.
 */
public final class CareerService
{
    /** Ticks of practice (or crew work) that make a working day. */
    public static final int MIN_PRACTICE_TICKS = 2000;
    /** Practising at least this much in a day keeps MineColonies' unemployment penalty from escalating. */
    public static final int UNEMPLOYMENT_RESET_TICKS = 5000;
    private static final double JOBLESS_PREF = 0.3;
    private static final int MAX_MASTER_CANDIDATES = 5;

    /** Skills to rate a calling by when the colony has no hut of it. */
    private static final Map<Calling, Skill[]> DEFAULT_SKILLS = new EnumMap<>(Calling.class);

    static
    {
        DEFAULT_SKILLS.put(Calling.FIELDS, new Skill[] {Skill.Stamina, Skill.Athletics});
        DEFAULT_SKILLS.put(Calling.HERDS, new Skill[] {Skill.Athletics, Skill.Stamina});
        DEFAULT_SKILLS.put(Calling.WILDS, new Skill[] {Skill.Focus, Skill.Agility});
        DEFAULT_SKILLS.put(Calling.STONE, new Skill[] {Skill.Strength, Skill.Stamina});
        DEFAULT_SKILLS.put(Calling.WORKSHOP, new Skill[] {Skill.Dexterity, Skill.Creativity});
        DEFAULT_SKILLS.put(Calling.KITCHEN, new Skill[] {Skill.Adaptability, Skill.Knowledge});
        DEFAULT_SKILLS.put(Calling.LORE, new Skill[] {Skill.Knowledge, Skill.Mana});
        DEFAULT_SKILLS.put(Calling.GUARD, new Skill[] {Skill.Adaptability, Skill.Stamina});
        DEFAULT_SKILLS.put(Calling.BUILDING, new Skill[] {Skill.Adaptability, Skill.Athletics});
    }

    /** What a career choice means. */
    public record Choice(Option option, int masterId, @Nullable Hiring.Window window, String label)
    {
    }

    private final SmartNpcRuntime rt;
    private final Hiring hiring;
    private final SplittableRandom rng = new SplittableRandom();
    private final Map<Integer, Long> lastDay = new HashMap<>();
    private final Map<Integer, long[]> quits = new HashMap<>();
    /** citizen key → its pending "join the crew" choice, recorded only if the builder takes it on */
    private final Map<String, CandidateScorer.Selection<Choice>> crewOffers = new HashMap<>();
    private long relationshipDay = -1;

    public CareerService(final SmartNpcRuntime rt)
    {
        this.rt = rt;
        this.hiring = new Hiring(rt, this);
    }

    public Hiring hiring()
    {
        return hiring;
    }

    private SmartNpcData data()
    {
        return rt.data();
    }

    public static boolean enabled()
    {
        return Config.ENABLED.get() && Config.CAREERS.get() != Config.Careers.OFF;
    }

    public static long day(final ServerLevel level)
    {
        return level.getDayTime() / 24000L;
    }

    // ---- records ----

    /** The citizen's record, created (with its makeup) the first time the mod sees it. */
    public CareerRecord record(final ICitizenData c)
    {
        final CareerRecord r = data().career(c.getColony().getID(), c.getId());
        if (r.uuid == null || !r.uuid.equals(c.getUUID()))
        {
            r.uuid = c.getUUID();
            r.makeup = null;
            r.net = null;
            r.netBlob = new byte[0];
        }
        if (r.makeup == null)
        {
            Makeup a = null;
            Makeup b = null;
            final List<ICitizenData> parents = Jobs.parents(c, c.getColony().getCitizenManager().getCitizens());
            if (!parents.isEmpty())
            {
                a = record(parents.get(0)).makeup;
            }
            if (parents.size() > 1)
            {
                b = record(parents.get(1)).makeup;
            }
            r.makeup = (a != null || b != null) ? Makeup.inherit(c.getUUID(), a, b) : Makeup.founder(c.getUUID());
            r.role = c.isChild() ? Role.CHILD : (c.getWorkBuilding() != null ? Role.WORKER : Role.JOBLESS);
            r.job = Jobs.jobPath(c);
            data().setDirty();
        }
        return r;
    }

    public PreferenceNet net(final CareerRecord r)
    {
        if (r.net == null)
        {
            r.net = PreferenceNet.fromBytes(r.netBlob, PreferenceNet.anchorFor(r.uuid, r.makeup, Personality.of(r.uuid)));
        }
        return r.net;
    }

    // ---- every 100 ticks ----

    public void observe(final IColony colony, final ServerLevel level)
    {
        if (!enabled())
        {
            return;
        }
        final long now = level.getGameTime();
        final long day = day(level);
        final List<ICitizenData> all = colony.getCitizenManager().getCitizens();
        for (final ICitizenData c : all)
        {
            final CareerRecord r = record(c);
            updateRole(colony, level, c, r, day, now);
            if (r.role == Role.WORKER && level.isDay())
            {
                r.workTicksSeen += 100;
                if (c.isIdleAtJob() || c.getJobStatus() == JobStatus.IDLE)
                {
                    r.idleTicksSeen += 100;
                }
            }
            if (r.noticeUntil > 0 && now >= r.noticeUntil)
            {
                leave(colony, level, c, r, false);
            }
        }
        hiring.update(colony, level);
        cleanupSeekingSigns(colony, level);
        final Long last = lastDay.get(colony.getID());
        if (last == null || last != day)
        {
            lastDay.put(colony.getID(), day);
            if (last != null)
            {
                dawn(colony, level, day);
            }
        }
    }

    private void updateRole(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long day, final long now)
    {
        if (c.isChild())
        {
            r.role = Role.CHILD;
            return;
        }
        if (r.role == Role.CHILD)
        {
            comingOfAge(colony, level, c, r, day);
        }
        if (c.getWorkBuilding() != null)
        {
            final String job = Jobs.jobPath(c);
            if (r.role != Role.WORKER || !job.equals(r.job))
            {
                final Calling was = r.role == Role.APPRENTICE ? masterCalling(colony, r) : null;
                if (r.role == Role.APPRENTICE && r.apprenticeDecision >= 0)
                {
                    final Calling now2 = Jobs.callingOf(c);
                    if (now2 != null && now2 == was)
                    {
                        data().careerBrain.ledger().addFeedback(r.apprenticeDecision, FeedbackSource.OUTCOME, 0.8);
                    }
                }
                r.role = Role.WORKER;
                r.job = job;
                r.roleSinceDay = day;
                r.masterId = -1;
                r.apprenticeDecision = -1;
                r.discontentDays = 0;
                r.stage = 0;
                r.promiseUntil = 0;
                r.promiseBroken = false;
                data().setDirty();
            }
            return;
        }
        if (r.role == Role.WORKER)
        {
            // lost the job (fired, or quit): a job taken within the decision window that ended this soon counts against it
            if (r.placedDecision >= 0 && now - r.placedTick < Config.CAREER_DECISION_TICKS.get())
            {
                data().careerBrain.ledger().addFeedback(r.placedDecision, FeedbackSource.OUTCOME, -0.8);
            }
            r.role = Role.JOBLESS;
            r.job = "";
            r.roleSinceDay = day;
            r.placedDecision = -1;
            data().setDirty();
        }
        if (r.role == Role.APPRENTICE && !validMaster(colony, r.masterId))
        {
            r.role = Role.JOBLESS;
            r.masterId = -1;
            r.roleSinceDay = day;
        }
    }

    private boolean validMaster(final IColony colony, final int masterId)
    {
        if (masterId < 0)
        {
            return false;
        }
        final ICitizenData m = colony.getCitizenManager().getCivilian(masterId);
        if (m == null || m.isChild() || Jobs.isGuard(m))
        {
            return false;
        }
        final WorkerBuildingModule mod = Jobs.moduleOf(m);
        return mod != null && Jobs.callingOf(mod) != null;
    }

    @Nullable
    public Calling masterCalling(final IColony colony, final CareerRecord r)
    {
        final ICitizenData m = r.masterId < 0 ? null : colony.getCitizenManager().getCivilian(r.masterId);
        return m == null ? null : Jobs.callingOf(m);
    }

    // ---- coming of age ----

    private void comingOfAge(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long day)
    {
        r.role = c.getWorkBuilding() != null ? Role.WORKER : Role.JOBLESS;
        r.roleSinceDay = day;
        final PreferenceNet net = net(r);
        // grew up watching its parents' trades: noisy first samples (watching isn't doing)
        for (final ICitizenData p : Jobs.parents(c, colony.getCitizenManager().getCitizens()))
        {
            data().relationships.seed(colony.getID(), c.getId(), p.getId(), Relationships.FAMILY, day);
            final WorkerBuildingModule m = Jobs.moduleOf(p);
            final Calling pc = m == null ? null : Jobs.callingOf(m);
            if (pc == null)
            {
                continue;
            }
            final WorkDay watched = new WorkDay(pc, true, Jobs.aptitude(c, m.getPrimarySkill(), m.getSecondarySkill(), Jobs.adults(colony)),
                Relationships.FAMILY, true, 0, 0.5, 0, 0, 0, 0, 0, 0);
            final CareerRecord pr = record(p);
            final double parentUnhappy = pr.week.isEmpty() || pr.meanWeek() >= 0.4 ? 0 : 0.1;
            final double s = WorkDay.clamp01(Satisfaction.expected(r.makeup, Satisfaction.Coefficients.of(Personality.of(r.uuid)), watched)
                + 0.20 * gauss() - parentUnhappy);
            net.learn(watched, s, 0.5);
        }
        refreshPrefs(colony, c, r, level.getGameTime());
        SmarterNpc.LOGGER.info("[smarternpc] {} came of age; calling: {}", c.getName(), r.calling().label());
        if (r.role == Role.JOBLESS)
        {
            decideJobless(colony, level, c, r, day, true);
        }
    }

    // ---- dawn ----

    private void dawn(final IColony colony, final ServerLevel level, final long day)
    {
        final long now = level.getGameTime();
        final List<ICitizenData> adults = Jobs.adults(colony);
        if (relationshipDay != day)
        {
            relationshipDay = day;
            data().relationships.dailyUpkeep(day);
        }
        for (final ICitizenData c : adults)
        {
            final CareerRecord r = record(c);
            if (r.lastDawnDay == day)
            {
                continue;
            }
            r.lastDawnDay = day;
            livedDay(colony, level, c, r, adults, now);
            refreshPrefs(colony, c, r, now);
            if (r.promiseUntil > 0 && now > r.promiseUntil)
            {
                r.promiseUntil = 0;
                r.promiseBroken = true;
                adjustGoodwill(c, -0.15, now);
                CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), "career.promise_broken"));
            }
            try
            {
                review(colony, level, c, r, day, now);
            }
            catch (final RuntimeException e)
            {
                SmarterNpc.LOGGER.error("[smarternpc] Career review failed for {}", c.getName(), e);
            }
            resetTallies(r);
        }
        swaps(colony, level, now);
        data().setDirty();
    }

    /** Felt satisfaction for the day just lived: trains the citizen's own network and pays the career brain. */
    private void livedDay(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final List<ICitizenData> adults,
        final long now)
    {
        WorkDay today = null;
        Calling calling = null;
        if (r.role == Role.WORKER && r.workTicksSeen > 0)
        {
            final WorkerBuildingModule m = Jobs.moduleOf(c);
            calling = m == null ? null : Jobs.callingOf(m);
            if (calling != null)
            {
                today = situation(colony, c, r, m, false, coworkerAffinity(c, m), now, r.workTicksSeen == 0 ? 0 : (double) r.idleTicksSeen / r.workTicksSeen);
            }
        }
        else if (r.role == Role.APPRENTICE && r.practiceTicks >= MIN_PRACTICE_TICKS)
        {
            final ICitizenData master = colony.getCitizenManager().getCivilian(r.masterId);
            final WorkerBuildingModule m = master == null ? null : Jobs.moduleOf(master);
            calling = m == null ? null : Jobs.callingOf(m);
            if (calling != null)
            {
                final double withMaster = r.practiceTicks == 0 ? 0 : (double) r.practiceTicksWithMaster / r.practiceTicks;
                today = situation(colony, c, r, m, true, data().relationships.get(c.getColony().getID(), c.getId(), master.getId()), now,
                    1 - withMaster);
                data().relationships.add(colony.getID(), c.getId(), master.getId(), 0.01 * (0.5 + withMaster), day(level));
            }
        }
        else if (r.crewTicks >= MIN_PRACTICE_TICKS)
        {
            calling = Calling.BUILDING;
            final Skill[] k = DEFAULT_SKILLS.get(Calling.BUILDING);
            today = new WorkDay(calling, true, Jobs.aptitude(c, k[0], k[1], adults), 0.5, false, r.daysAt[calling.ordinal()],
                recent(r, calling), r.levelsAt[calling.ordinal()], r.thanksAt[calling.ordinal()], 0.1, moodDelta(c, r), goodwill(c, now),
                r.retentionBonus(now));
        }

        final int skillSum = Jobs.skillSum(c);
        final int gained = r.skillSumAtDawn < 0 ? 0 : Math.max(0, skillSum - r.skillSumAtDawn);
        r.skillSumAtDawn = skillSum;

        if ((r.role == Role.APPRENTICE && r.practiceTicks >= UNEMPLOYMENT_RESET_TICKS) || r.crewTicks >= UNEMPLOYMENT_RESET_TICKS)
        {
            resetUnemployment(c);
        }
        if (today == null)
        {
            return;
        }
        final double felt = Satisfaction.felt(r.makeup, Personality.of(r.uuid), today, rng);
        final double adaptability = c.getCitizenSkillHandler().getLevel(Skill.Adaptability) / 50.0;
        net(r).learn(today, felt, 0.5 + adaptability);
        final int i = calling.ordinal();
        r.daysAt[i]++;
        r.recentAt[i] = r.daysAt[i] == 1 ? felt : 0.6 * r.recentAt[i] + 0.4 * felt;
        r.levelsAt[i] += gained;
        r.thanksAt[i] += r.thanksToday;
        final double idle = today.idleShare();
        r.idleAt[i] = r.daysAt[i] == 1 ? idle : 0.7 * r.idleAt[i] + 0.3 * idle;
        r.week.addLast(felt);
        while (r.week.size() > 7)
        {
            r.week.removeFirst();
        }
        if (r.openDecision >= 0)
        {
            data().careerBrain.ledger().addFeedback(r.openDecision, FeedbackSource.SELF, 2 * (felt - 0.5) / 3.0);
            if (gained > 0)
            {
                data().careerBrain.ledger().addFeedback(r.openDecision, FeedbackSource.OUTCOME, Math.min(0.5, 0.1 * gained));
            }
        }
    }

    private void resetTallies(final CareerRecord r)
    {
        r.practiceTicks = 0;
        r.practiceTicksWithMaster = 0;
        r.crewTicks = 0;
        r.idleTicksSeen = 0;
        r.workTicksSeen = 0;
        r.thanksToday = 0;
    }

    /** Stores the network's rating of every calling (neutral mood, the citizen's experience and skills). */
    public void refreshPrefs(final IColony colony, final ICitizenData c, final CareerRecord r, final long now)
    {
        final PreferenceNet net = net(r);
        final List<ICitizenData> adults = Jobs.adults(colony);
        final Map<Calling, Skill[]> skills = callingSkills(colony);
        for (final Calling k : Calling.values())
        {
            final Skill[] s = skills.get(k);
            final WorkDay d = new WorkDay(k, false, Jobs.aptitude(c, s[0], s[1], adults), 0.5, familyIn(colony, c, k), r.daysAt[k.ordinal()],
                recent(r, k), r.levelsAt[k.ordinal()], r.thanksAt[k.ordinal()], r.idleAt[k.ordinal()], 0, goodwill(c, now), r.retentionBonus(now));
            r.prefs[k.ordinal()] = net.predict(d);
        }
    }

    private static double recent(final CareerRecord r, final Calling k)
    {
        return r.daysAt[k.ordinal()] == 0 ? 0.5 : r.recentAt[k.ordinal()];
    }

    /** The citizen's view of a concrete job: a hut's worker module, as apprentice or job holder. */
    public WorkDay situation(final IColony colony, final ICitizenData c, final CareerRecord r, final WorkerBuildingModule m, final boolean apprentice,
        final double affinity, final long now, final double idle)
    {
        final Calling k = Jobs.callingOf(m);
        final Calling calling = k == null ? Calling.BUILDING : k;
        final int i = calling.ordinal();
        return new WorkDay(calling, apprentice, Jobs.aptitude(c, m.getPrimarySkill(), m.getSecondarySkill(), Jobs.adults(colony)), affinity,
            familyAt(colony, c, m), r.daysAt[i], recent(r, calling), r.levelsAt[i], r.thanksAt[i], idle, moodDelta(c, r), goodwill(c, now),
            r.retentionBonus(now));
    }

    /** How much the citizen expects to enjoy a hut's job, with today's mood taken out. */
    public double rate(final IColony colony, final ICitizenData c, final WorkerBuildingModule m, final boolean apprentice, final double affinity,
        final long now)
    {
        final CareerRecord r = record(c);
        final Calling k = Jobs.callingOf(m);
        final double idle = k == null ? 0.1 : r.idleAt[k.ordinal()];
        return net(r).predict(situation(colony, c, r, m, apprentice, affinity, now, idle).neutralMood());
    }

    private Map<Calling, Skill[]> callingSkills(final IColony colony)
    {
        final Map<Calling, Skill[]> out = new EnumMap<>(DEFAULT_SKILLS);
        for (final IBuilding b : colony.getServerBuildingManager().getBuildings().values())
        {
            for (final WorkerBuildingModule m : Jobs.workerModules(b))
            {
                final Calling k = Jobs.callingOf(m);
                if (k != null)
                {
                    out.put(k, new Skill[] {m.getPrimarySkill(), m.getSecondarySkill()});
                }
            }
        }
        return out;
    }

    private boolean familyAt(final IColony colony, final ICitizenData c, final WorkerBuildingModule m)
    {
        for (final ICitizenData o : m.getAssignedCitizen())
        {
            if (o.getId() != c.getId() && Jobs.family(c, o))
            {
                return true;
            }
        }
        return false;
    }

    private boolean familyIn(final IColony colony, final ICitizenData c, final Calling k)
    {
        for (final ICitizenData o : colony.getCitizenManager().getCitizens())
        {
            if (o.getId() != c.getId() && Jobs.family(c, o) && Jobs.callingOf(o) == k)
            {
                return true;
            }
        }
        return false;
    }

    private double coworkerAffinity(final ICitizenData c, final WorkerBuildingModule m)
    {
        double sum = 0;
        int n = 0;
        for (final ICitizenData o : m.getAssignedCitizen())
        {
            if (o.getId() != c.getId())
            {
                sum += data().relationships.get(c.getColony().getID(), c.getId(), o.getId());
                n++;
            }
        }
        return n == 0 ? 0.5 : sum / n;
    }

    private double moodDelta(final ICitizenData c, final CareerRecord r)
    {
        try
        {
            final double happiness = c.getCitizenHappinessHandler().getHappiness(c.getColony(), c) / 10.0;
            return happiness - r.makeup.baselineMood();
        }
        catch (final RuntimeException e)
        {
            return 0;
        }
    }

    private double goodwill(final ICitizenData c, final long now)
    {
        final Goodwill g = data().goodwill.get(SmartNpcData.citizenKey(c.getColony().getID(), c.getId()));
        return g == null ? 0 : g.current(now);
    }

    private void adjustGoodwill(final ICitizenData c, final double delta, final long now)
    {
        final Goodwill g = data().goodwillOf(c.getColony().getID(), c.getId());
        g.value = Math.max(0, Math.min(1, g.current(now) + delta));
    }

    private static void resetUnemployment(final ICitizenData c)
    {
        try
        {
            final IHappinessModifier m = c.getCitizenHappinessHandler().getModifier("unemployment");
            if (m instanceof ITimeBasedHappinessModifier t)
            {
                t.reset();
            }
        }
        catch (final RuntimeException ignored)
        {
            // no such modifier in this MineColonies version
        }
    }

    private double gauss()
    {
        final double u = Math.max(1e-12, rng.nextDouble());
        return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * rng.nextDouble());
    }

    // ---- reviews and decisions ----

    private void review(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long day, final long now)
    {
        switch (r.role)
        {
            case JOBLESS -> decideJobless(colony, level, c, r, day, false);
            case APPRENTICE -> {
                if (day - r.apprenticeSinceDay >= Config.MIN_TRIAL_DAYS.get())
                {
                    decideApprentice(colony, level, c, r, day);
                }
            }
            case WORKER -> discontent(colony, level, c, r, day, now);
            default -> {
            }
        }
    }

    /** Masters a citizen could apprentice under: workers in huts with a calling, parents first. */
    private List<ICitizenData> masters(final IColony colony, final ICitizenData c, final CareerRecord r)
    {
        final List<ICitizenData> parents = Jobs.parents(c, colony.getCitizenManager().getCitizens());
        final List<ICitizenData> out = new ArrayList<>();
        for (final ICitizenData m : colony.getCitizenManager().getCitizens())
        {
            if (m.getId() == c.getId() || m.getId() == r.masterId || !validMaster(colony, m.getId()) || apprenticesOf(colony, m.getId()) >= Config.MAX_APPRENTICES_PER_MASTER.get())
            {
                continue;
            }
            out.add(m);
        }
        final long now = colony.getWorld().getGameTime();
        out.sort(Comparator.comparingDouble((ICitizenData m) -> -(parents.contains(m) ? 1.0 : 0.0)
            - rate(colony, c, Jobs.moduleOf(m), true, data().relationships.get(colony.getID(), c.getId(), m.getId()), now)));
        return out.size() > MAX_MASTER_CANDIDATES ? out.subList(0, MAX_MASTER_CANDIDATES) : out;
    }

    public int apprenticesOf(final IColony colony, final int masterId)
    {
        int n = 0;
        for (final CareerRecord o : data().careers.values())
        {
            if (o.colonyId == colony.getID() && o.role == Role.APPRENTICE && o.masterId == masterId)
            {
                n++;
            }
        }
        return n;
    }

    private void decideJobless(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long day,
        final boolean comingOfAge)
    {
        if (rt.militia() != null && rt.militia().serving(c))
        {
            return;
        }
        final List<Candidate<Choice>> options = new ArrayList<>();
        final long now = level.getGameTime();
        for (final ICitizenData m : masters(colony, c, r))
        {
            options.add(candidate(colony, c, r, Option.APPRENTICE, m, null, now));
        }
        for (final Hiring.Window w : hiring.knownBy(colony, c))
        {
            options.add(candidate(colony, c, r, Option.TAKE, null, w, now));
        }
        options.add(candidate(colony, c, r, Option.IDLE, null, null, now));
        choose(colony, level, c, r, options, day, comingOfAge ? "coming of age" : "jobless");
    }

    private void decideApprentice(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long day)
    {
        final long now = level.getGameTime();
        final List<Candidate<Choice>> options = new ArrayList<>();
        options.add(candidate(colony, c, r, Option.STAY, null, null, now));
        for (final ICitizenData m : masters(colony, c, r))
        {
            options.add(candidate(colony, c, r, Option.APPRENTICE, m, null, now));
        }
        for (final Hiring.Window w : hiring.knownBy(colony, c))
        {
            options.add(candidate(colony, c, r, Option.TAKE, null, w, now));
        }
        if (options.size() > 1)
        {
            choose(colony, level, c, r, options, day, "apprentice review");
        }
    }

    /** A builder offers day labor on its crew (Feature 3): join, or keep what it has? */
    public boolean considerCrew(final IColony colony, final ServerLevel level, final ICitizenData c)
    {
        final CareerRecord r = record(c);
        if (!Jobs.jobless(c) || r.noticeUntil > 0)
        {
            return false;
        }
        final long now = level.getGameTime();
        final List<Candidate<Choice>> options = new ArrayList<>();
        options.add(candidate(colony, c, r, r.role == Role.APPRENTICE ? Option.STAY : Option.IDLE, null, null, now));
        options.add(candidate(colony, c, r, Option.JOIN_CREW, null, null, now));
        final CandidateScorer.Selection<Choice> sel = data().careerBrain.select(options, rt.personality(c).temperature());
        if (sel.chosen().payload().option() != Option.JOIN_CREW)
        {
            crewOffers.remove(r.key());
            return false;
        }
        // the decision is only recorded if the builder actually takes this volunteer on (joinedCrew)
        crewOffers.put(r.key(), sel);
        return true;
    }

    /** The builder took this volunteer on: its decision to join now counts (and earns its crew days). */
    public void joinedCrew(final ICitizenData c, final long now)
    {
        final CareerRecord r = record(c);
        final CandidateScorer.Selection<Choice> sel = crewOffers.remove(r.key());
        if (sel != null)
        {
            r.openDecision = data().careerBrain.ledger().open(sel.chosen(), sel.chosenProbability(), now, Config.CAREER_DECISION_TICKS.get());
            r.openOption = Option.JOIN_CREW.name();
        }
    }

    /** Militia service (Feature 4) counts as a day at the Guard calling: practice XP is given by the caller. */
    public void servedAs(final IColony colony, final ServerLevel level, final ICitizenData c, final Skill primary, final Skill secondary,
        final double affinityWithGuard)
    {
        final CareerRecord r = record(c);
        final long now = level.getGameTime();
        final Calling k = Calling.GUARD;
        final WorkDay d = new WorkDay(k, true, Jobs.aptitude(c, primary, secondary, Jobs.adults(colony)), affinityWithGuard, false,
            r.daysAt[k.ordinal()], recent(r, k), r.levelsAt[k.ordinal()], r.thanksAt[k.ordinal()], 0, moodDelta(c, r), goodwill(c, now),
            r.retentionBonus(now));
        final double felt = Satisfaction.felt(r.makeup, Personality.of(r.uuid), d, rng);
        net(r).learn(d, felt, 0.75);
        final int i = Calling.GUARD.ordinal();
        r.daysAt[i]++;
        r.recentAt[i] = r.daysAt[i] == 1 ? felt : 0.6 * r.recentAt[i] + 0.4 * felt;
        refreshPrefs(colony, c, r, now);
        data().setDirty();
    }

    /** A citizen just heard of an opening: apply, or keep what it has? */
    public void considerOpening(final IColony colony, final ServerLevel level, final ICitizenData c, final Hiring.Window w)
    {
        final CareerRecord r = record(c);
        if (r.role == Role.CHILD || (r.role == Role.WORKER && r.stage == 0) || r.noticeUntil > 0)
        {
            return;
        }
        final long now = level.getGameTime();
        final List<Candidate<Choice>> options = new ArrayList<>();
        options.add(candidate(colony, c, r, r.role == Role.JOBLESS ? Option.IDLE : Option.STAY, null, null, now));
        options.add(candidate(colony, c, r, Option.TAKE, null, w, now));
        choose(colony, level, c, r, options, day(level), "heard of an opening");
    }

    private void discontent(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long day, final long now)
    {
        final WorkerBuildingModule m = Jobs.moduleOf(c);
        if (m == null || Jobs.callingOf(m) == null || day - r.roleSinceDay < Config.MIN_TENURE_DAYS.get() || r.noticeUntil > 0
            || now < r.retainedUntil || now < r.encouragedUntil)
        {
            r.discontentDays = 0;
            return;
        }
        final double current = rate(colony, c, m, false, coworkerAffinity(c, m), now);
        final double gap = r.prefs[r.calling().ordinal()] - current;
        if (current >= 0.4 || gap < 0.2 || r.calling() == Jobs.callingOf(m))
        {
            if (r.stage > 0)
            {
                CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), "career.settled"));
            }
            r.discontentDays = 0;
            r.stage = 0;
            return;
        }
        r.discontentDays++;
        if (r.discontentDays < Config.DISCONTENT_DAYS.get())
        {
            return;
        }
        final List<Candidate<Choice>> options = new ArrayList<>();
        options.add(candidate(colony, c, r, Option.STAY, null, null, now));
        options.add(candidate(colony, c, r, Option.SEEK, null, null, now));
        options.add(candidate(colony, c, r, Option.QUIT, null, null, now));
        for (final Hiring.Window w : hiring.knownBy(colony, c))
        {
            options.add(candidate(colony, c, r, Option.TAKE, null, w, now));
        }
        choose(colony, level, c, r, options, day, "unhappy at work");
    }

    private Candidate<Choice> candidate(final IColony colony, final ICitizenData c, final CareerRecord r, final Option option,
        @Nullable final ICitizenData master, @Nullable final Hiring.Window w, final long now)
    {
        final Personality p = rt.personality(c);
        double pref = JOBLESS_PREF;
        double confidence = 0;
        double aptitude = 0.5;
        boolean parentTrade = false;
        boolean masterIsParent = false;
        double masterAffinity = 0.5;
        double masterSkill = 0;
        double masterLoad = 0;
        double masterOwn = 0.5;
        boolean leavesEmpty = false;
        boolean manual = false;
        int competitors = 0;
        double openDays = 0;
        String label = option.name().toLowerCase();
        final List<ICitizenData> parents = Jobs.parents(c, colony.getCitizenManager().getCitizens());

        final WorkerBuildingModule own = Jobs.moduleOf(c);
        final ICitizenData curMaster = r.role == Role.APPRENTICE ? colony.getCitizenManager().getCivilian(r.masterId) : null;
        final WorkerBuildingModule curMod = own != null ? own : (curMaster == null ? null : Jobs.moduleOf(curMaster));
        final double currentPref = curMod == null ? JOBLESS_PREF
            : rate(colony, c, curMod, own == null, own != null ? coworkerAffinity(c, own) : data().relationships.get(colony.getID(), c.getId(), curMaster.getId()), now);
        final Calling curCalling = curMod == null ? null : Jobs.callingOf(curMod);
        final double currentConf = curCalling == null ? 0 : Math.min(1, r.daysAt[curCalling.ordinal()] / (r.daysAt[curCalling.ordinal()] + 3.0));

        WorkerBuildingModule target = null;
        if (option == Option.APPRENTICE && master != null)
        {
            target = Jobs.moduleOf(master);
            masterAffinity = data().relationships.get(colony.getID(), c.getId(), master.getId());
            pref = rate(colony, c, target, true, masterAffinity, now);
            masterIsParent = parents.contains(master);
            masterSkill = master.getCitizenSkillHandler().getLevel(target.getPrimarySkill()) / 99.0;
            masterLoad = apprenticesOf(colony, master.getId()) / (double) Config.MAX_APPRENTICES_PER_MASTER.get();
            masterOwn = record(master).prefs[Jobs.callingOf(target).ordinal()];
            label = "apprentice under " + master.getName() + " (" + Jobs.jobPath(target) + ")";
        }
        else if (option == Option.TAKE && w != null)
        {
            target = w.module(colony);
            if (target != null)
            {
                pref = rate(colony, c, target, false, 0.5, now);
                competitors = w.applicants.size();
                openDays = (now - w.opened) / 24000.0;
                label = "take the " + w.job + " job";
            }
        }
        else if (option == Option.STAY || option == Option.SEEK || option == Option.QUIT)
        {
            pref = currentPref;
            if (own != null)
            {
                leavesEmpty = own.getAssignedCitizen().size() <= 1;
                manual = !BuildingUtils.canAutoHire(c.getWorkBuilding(), own.getHiringMode(), own.getJobEntry());
            }
        }
        else if (option == Option.JOIN_CREW)
        {
            pref = r.prefs[Calling.BUILDING.ordinal()];
        }
        if (target != null)
        {
            aptitude = Jobs.aptitude(c, target.getPrimarySkill(), target.getSecondarySkill(), Jobs.adults(colony));
            final Calling tc = Jobs.callingOf(target);
            if (tc != null)
            {
                confidence = Math.min(1, r.daysAt[tc.ordinal()] / (r.daysAt[tc.ordinal()] + 3.0));
                for (final ICitizenData par : parents)
                {
                    parentTrade |= Jobs.callingOf(par) == tc;
                }
            }
        }
        int jobless = 0;
        int adultsN = 0;
        for (final ICitizenData o : colony.getCitizenManager().getCitizens())
        {
            if (!o.isChild())
            {
                adultsN++;
                if (o.getWorkBuilding() == null)
                {
                    jobless++;
                }
            }
        }
        final double joblessShare = adultsN == 0 ? 0 : (double) jobless / adultsN;
        final double slotsPerJobless = jobless == 0 ? 1 : Math.min(1, hiring.openCount(colony) / (double) jobless);
        double happiness = 0.5;
        try
        {
            happiness = c.getCitizenHappinessHandler().getHappiness(colony, c) / 10.0;
        }
        catch (final RuntimeException ignored)
        {
            // keep default
        }
        final CareerFeatures.Facts f = new CareerFeatures.Facts(option, p, r.makeup.baselineMood(), pref, confidence, aptitude, parentTrade,
            masterIsParent, masterAffinity, masterSkill, masterLoad, masterOwn, r.role == Role.WORKER, currentPref, currentConf,
            Math.max(0, dayOf(colony) - r.roleSinceDay), r.trend(), r.switches,
            r.prefs[r.calling().ordinal()] - currentPref, leavesEmpty, manual, competitors, openDays, goodwill(c, now), happiness,
            r.promiseUntil > now, r.stage, r.timesRetained, joblessShare, slotsPerJobless);
        return new Candidate<>(CareerFeatures.encode(f), CareerFeatures.heuristic(f), new Choice(option, master == null ? -1 : master.getId(), w, label));
    }

    private static long dayOf(final IColony colony)
    {
        return colony.getWorld().getDayTime() / 24000L;
    }

    private void choose(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final List<Candidate<Choice>> options,
        final long day, final String why)
    {
        if (options.isEmpty())
        {
            return;
        }
        final Personality p = rt.personality(c);
        final CandidateScorer.Selection<Choice> sel = data().careerBrain.select(options, p.temperature());
        final Choice choice = sel.chosen().payload();
        if (Config.DEBUG_LOG.get())
        {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < options.size(); i++)
            {
                sb.append(String.format("%n    %s %-40s h=%.2f score=%.2f p=%.2f", i == sel.index() ? "->" : "  ", options.get(i).payload().label(),
                    options.get(i).heuristic(), sel.scores()[i], sel.probabilities()[i]));
            }
            SmarterNpc.LOGGER.info("[smarternpc] {} career decision ({}):{}", c.getName(), why, sb);
        }
        final long now = level.getGameTime();
        final boolean noOp = choice.option() == Option.STAY || choice.option() == Option.IDLE;
        if (noOp && options.size() > 1)
        {
            // staying put is a decision too, but only worth learning from when there was a real alternative
            r.openDecision = data().careerBrain.ledger().open(sel.chosen(), sel.chosenProbability(), now, Config.CAREER_DECISION_TICKS.get());
            r.openOption = choice.option().name();
            return;
        }
        if (noOp)
        {
            return;
        }
        final long id = data().careerBrain.ledger().open(sel.chosen(), sel.chosenProbability(), now, Config.CAREER_DECISION_TICKS.get());
        r.openDecision = id;
        r.openOption = choice.option().name();
        apply(colony, level, c, r, choice, id, day);
        data().setDirty();
    }

    private void apply(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final Choice choice, final long id,
        final long day)
    {
        final Personality p = rt.personality(c);
        final long now = level.getGameTime();
        switch (choice.option())
        {
            case APPRENTICE -> {
                final ICitizenData m = colony.getCitizenManager().getCivilian(choice.masterId());
                if (m == null)
                {
                    return;
                }
                final boolean switching = r.role == Role.APPRENTICE;
                if (switching && r.masterId >= 0)
                {
                    masterVerdict(colony, c, r, false);
                    r.switches++;
                }
                r.role = Role.APPRENTICE;
                r.masterId = m.getId();
                r.apprenticeSinceDay = day;
                r.apprenticeDecision = id;
                final Component trade = Component.translatable(m.getWorkBuilding().getBuildingDisplayName());
                CitizenChat.say(level, c, CitizenChat.line(p, switching ? "career.switch" : "career.apprentice", m.getName(), trade)
                    .append(feedback("career", id)));
            }
            case TAKE -> {
                if (choice.window() != null)
                {
                    hiring.apply(choice.window(), c, id);
                    CitizenChat.say(level, c, CitizenChat.line(p, "career.apply", choice.window().job));
                }
            }
            case SEEK -> seek(colony, level, c, r, now);
            case QUIT -> {
                if (!giveNotice(colony, level, c, r, now))
                {
                    seek(colony, level, c, r, now);
                }
            }
            default -> {
            }
        }
    }

    /** The master rates an apprenticeship that ends: progress times its helpfulness. */
    private void masterVerdict(final IColony colony, final ICitizenData c, final CareerRecord r, final boolean hired)
    {
        final ICitizenData m = colony.getCitizenManager().getCivilian(r.masterId);
        if (m == null || r.apprenticeDecision < 0)
        {
            return;
        }
        final double progress = Math.min(1, r.week.isEmpty() ? 0 : r.meanWeek());
        final double v = 0.3 * (2 * progress - 1) * (0.5 + rt.personality(m).helpfulness());
        data().careerBrain.ledger().addFeedback(r.apprenticeDecision, FeedbackSource.NPC, Math.max(-0.3, Math.min(0.3, v)));
        data().relationships.add(colony.getID(), c.getId(), m.getId(), v > 0 ? 0.05 : -0.03, dayOf(colony));
    }

    // ---- discontent: complaining and seeking ----

    private void seek(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long now)
    {
        final Personality p = rt.personality(c);
        final String calling = r.calling().label();
        if (r.stage < 1)
        {
            r.stage = 1;
            CitizenChat.say(level, c, CitizenChat.line(p, "career.grumble", calling));
            return;
        }
        if (r.stage < 2)
        {
            if (playerNear(level, c))
            {
                r.stage = 2;
                CitizenChat.say(level, c, CitizenChat.line(p, "career.ask", calling).append(askButtons(c)));
            }
            else
            {
                CitizenChat.say(level, c, CitizenChat.line(p, "career.grumble", calling));
            }
            return;
        }
        r.stage = 3;
        CitizenChat.say(level, c, CitizenChat.line(p, "career.seeking", calling));
        // and puts it on the board: a [Seeking] sign (its own, if the board is full)
        final com.kenmunk.smarternpc.data.BoardRecord board = com.kenmunk.smarternpc.board.BoardService.nearestBoard(data(), colony.getID(),
            com.kenmunk.smarternpc.board.BoardService.dim(level), c.getEntity().map(e -> e.blockPosition()).orElse(colony.getCenter()));
        if (board != null && com.kenmunk.smarternpc.board.BoardService.find(data(), com.kenmunk.smarternpc.data.SignAssignment.seeking(colony.getID(),
            c.getId())) == null)
        {
            rt.visits().request(c, com.kenmunk.smarternpc.colony.VisitService.Purpose.POST, board, now);
        }
    }

    /** At the board: a worker who is seeking posts (or refreshes) its [Seeking] sign. */
    public void arrivedAtBoard(final ServerLevel level, final ICitizenData c, final com.kenmunk.smarternpc.data.BoardRecord board)
    {
        if (!enabled() || c.isChild())
        {
            return;
        }
        final CareerRecord r = record(c);
        if (r.role != Role.WORKER || r.stage < 3 || r.noticeUntil > 0)
        {
            return;
        }
        final String job = c.getJob() == null ? "?" : Component.translatable(c.getJob().getJobRegistryEntry().getTranslationKey()).getString();
        final net.minecraft.core.BlockPos pos = com.kenmunk.smarternpc.board.BoardService.post(level, board,
            com.kenmunk.smarternpc.data.SignAssignment.seeking(c.getColony().getID(), c.getId()),
            com.kenmunk.smarternpc.board.SignTexts.seeking(c.getName(), job, r.calling().label()), data(), c);
        if (pos != null)
        {
            CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), "career.posted_seeking", r.calling().label()));
        }
    }

    /** seeker key → colonists who read its [Seeking] sign */
    private final Map<String, java.util.Set<Integer>> seekReaders = new HashMap<>();

    /** A colonist read a [Seeking] sign. */
    public void readSeeking(final ICitizenData reader, final int seekerId)
    {
        seekReaders.computeIfAbsent(SmartNpcData.citizenKey(reader.getColony().getID(), seekerId), k -> new java.util.HashSet<>()).add(reader.getId());
    }

    private boolean knowsSeeker(final IColony colony, final ICitizenData reader, final ICitizenData seeker)
    {
        final java.util.Set<Integer> readers = seekReaders.get(SmartNpcData.citizenKey(colony.getID(), seeker.getId()));
        return readers != null && readers.contains(reader.getId());
    }

    /** [Seeking] signs come down when their worker settles, gives notice, or moves. */
    private void cleanupSeekingSigns(final IColony colony, final ServerLevel level)
    {
        for (final Map.Entry<net.minecraft.core.BlockPos, com.kenmunk.smarternpc.data.SignAssignment> e
            : com.kenmunk.smarternpc.board.BoardService.all(data(), colony.getID(), com.kenmunk.smarternpc.data.SignAssignment.Kind.SEEKING).entrySet())
        {
            final ICitizenData c = colony.getCitizenManager().getCivilian(e.getValue().needId());
            final CareerRecord r = c == null ? null : record(c);
            if (r == null || r.role != Role.WORKER || r.stage < 3 || r.noticeUntil > 0)
            {
                com.kenmunk.smarternpc.board.BoardService.clearSlot(level, data(), e.getKey());
                seekReaders.remove(SmartNpcData.citizenKey(colony.getID(), e.getValue().needId()));
            }
        }
    }

    public static boolean playerNear(final ServerLevel level, final ICitizenData c)
    {
        final int range = Config.PLAYER_HEARING_RANGE.get();
        return c.getEntity().isPresent() && !level.getEntitiesOfClass(Player.class, c.getEntity().get().getBoundingBox().inflate(range)).isEmpty();
    }

    public static MutableComponent askButtons(final ICitizenData c)
    {
        final String base = "/smartnpc career answer " + c.getColony().getID() + " " + c.getId() + " ";
        return Component.literal(" ").append(button("Encourage", ChatFormatting.GREEN, base + "encourage", "Goodwill rises; they give it another go"))
            .append(" ").append(button("Find me a place", ChatFormatting.AQUA, base + "place",
                "Promise to move them: they get priority for openings in their calling. A broken promise makes them resentful."))
            .append(" ").append(button("Not now", ChatFormatting.GRAY, base + "notnow", "Goodwill falls; the discontent continues"));
    }

    public static MutableComponent feedback(final String brain, final long id)
    {
        return Component.literal(" ").append(button("Good", ChatFormatting.GREEN, "/smartnpc rate " + brain + " " + id + " good", "Reward this decision"))
            .append(" ").append(button("Bad", ChatFormatting.RED, "/smartnpc rate " + brain + " " + id + " bad", "Penalize this decision"));
    }

    public static MutableComponent button(final String label, final ChatFormatting color, final String command, final String hover)
    {
        return Component.literal("[" + label + "]").withStyle(s -> s.withColor(color).withBold(true)
            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    // ---- notice and the price to stay ----

    private boolean giveNotice(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final long now)
    {
        final WorkerBuildingModule m = Jobs.moduleOf(c);
        if (Config.CAREERS.get() != Config.Careers.AUTO || m == null || colony.getRaiderManager().isRaided()
            || !BuildingUtils.canAutoHire(c.getWorkBuilding(), m.getHiringMode(), m.getJobEntry()) || !quitAllowedToday(colony, level))
        {
            return false;
        }
        if (!r.promiseBroken && !hasReplacement(colony, c, m, now))
        {
            return false;
        }
        final double skill = c.getCitizenSkillHandler().getLevel(m.getPrimarySkill());
        final double gap = r.prefs[r.calling().ordinal()] - rate(colony, c, m, false, coworkerAffinity(c, m), now);
        final int tier = Pricing.retentionTier(skill, gap, r.timesRetained, goodwill(c, now));
        final List<Item> items = RecruitItems.at(tier);
        final Item item = items.get(Math.floorMod(c.getId() * 31 + r.timesRetained, items.size()));
        r.noticeTier = tier;
        r.noticeItem = RecruitItems.id(item);
        r.noticeCount = Pricing.recruitCount(tier);
        r.noticeUntil = now + Config.NOTICE_TICKS.get();
        r.stage = 4;
        final Component price = Component.literal(r.noticeCount + " ").append(new ItemStack(item).getHoverName());
        final MutableComponent line = CitizenChat.line(rt.personality(c), "career.notice", Component.translatable(c.getWorkBuilding().getBuildingDisplayName()), price);
        final MutableComponent full = CitizenChat.prefix(c).append(line).append(noticeButtons(c, price));
        for (final Player pl : colony.getMessagePlayerEntities())
        {
            pl.sendSystemMessage(full);
        }
        SmarterNpc.LOGGER.info("[smarternpc] {} gave notice at the {}; price to stay: {} {}", c.getName(), Jobs.jobPath(m), r.noticeCount, r.noticeItem);
        return true;
    }

    private boolean hasReplacement(final IColony colony, final ICitizenData c, final WorkerBuildingModule m, final long now)
    {
        for (final ICitizenData o : colony.getCitizenManager().getCitizens())
        {
            if (o.getId() == c.getId() || !Jobs.jobless(o))
            {
                continue;
            }
            final CareerRecord or = record(o);
            if (or.role == Role.APPRENTICE && or.masterId >= 0)
            {
                final ICitizenData master = colony.getCitizenManager().getCivilian(or.masterId);
                if (master != null && master.getWorkBuilding() == c.getWorkBuilding())
                {
                    return true;
                }
            }
            if (rate(colony, o, m, false, 0.5, now) >= 0.5)
            {
                return true;
            }
        }
        return false;
    }

    private boolean quitAllowedToday(final IColony colony, final ServerLevel level)
    {
        final long day = day(level);
        final long[] q = quits.computeIfAbsent(colony.getID(), k -> new long[] {day, 0});
        if (q[0] != day)
        {
            q[0] = day;
            q[1] = 0;
        }
        if (q[1] >= Config.MAX_QUITS_PER_DAY.get())
        {
            return false;
        }
        q[1]++;
        return true;
    }

    private static MutableComponent noticeButtons(final ICitizenData c, final Component price)
    {
        final String base = "/smartnpc career answer " + c.getColony().getID() + " " + c.getId() + " ";
        return Component.literal(" ").append(button("Pay " + price.getString(), ChatFormatting.GOLD, base + "pay",
                "They stay, signed on for a while. The payment is used up, like a recruit fee."))
            .append(" ").append(button("Let them go", ChatFormatting.GRAY, base + "letgo", "They leave the job now and look for their calling"));
    }

    /** Leaves the job: notice ran out, or the player let them go. */
    private void leave(final IColony colony, final ServerLevel level, final ICitizenData c, final CareerRecord r, final boolean letGo)
    {
        r.noticeUntil = 0;
        r.stage = 0;
        r.discontentDays = 0;
        final WorkerBuildingModule m = Jobs.moduleOf(c);
        if (m == null)
        {
            return;
        }
        final Component hut = Component.translatable(c.getWorkBuilding().getBuildingDisplayName());
        Hiring.byMod(() -> m.removeCitizen(c));
        r.switches++;
        CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), "career.left", hut, r.calling().label()));
        if (letGo && r.openDecision >= 0)
        {
            data().careerBrain.ledger().addFeedback(r.openDecision, FeedbackSource.PLAYER, 1.0);
        }
        data().setDirty();
    }

    // ---- swaps ----

    private void swaps(final IColony colony, final ServerLevel level, final long now)
    {
        final List<ICitizenData> seekers = new ArrayList<>();
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            final CareerRecord r = record(c);
            if (r.role == Role.WORKER && r.stage >= 2 && r.noticeUntil == 0)
            {
                seekers.add(c);
            }
        }
        for (int i = 0; i < seekers.size(); i++)
        {
            for (int j = i + 1; j < seekers.size(); j++)
            {
                final ICitizenData a = seekers.get(i);
                final ICitizenData b = seekers.get(j);
                final WorkerBuildingModule ma = Jobs.moduleOf(a);
                final WorkerBuildingModule mb = Jobs.moduleOf(b);
                if (ma == null || mb == null || ma == mb || !BuildingUtils.canAutoHire(a.getWorkBuilding(), ma.getHiringMode(), ma.getJobEntry())
                    || !BuildingUtils.canAutoHire(b.getWorkBuilding(), mb.getHiringMode(), mb.getJobEntry()))
                {
                    continue;
                }
                // no telepathy: with a board, one of them must have read the other's [Seeking] sign
                final boolean board = !com.kenmunk.smarternpc.board.BoardService.boardsOf(data(), colony.getID(),
                    com.kenmunk.smarternpc.board.BoardService.dim(level)).isEmpty();
                if (board && !knowsSeeker(colony, a, b) && !knowsSeeker(colony, b, a))
                {
                    continue;
                }
                final double aOwn = rate(colony, a, ma, false, 0.5, now);
                final double aOther = rate(colony, a, mb, false, 0.5, now);
                final double bOwn = rate(colony, b, mb, false, 0.5, now);
                final double bOther = rate(colony, b, ma, false, 0.5, now);
                if (aOther > aOwn + 0.15 && bOther > bOwn + 0.15)
                {
                    Hiring.byMod(() -> {
                        ma.removeCitizen(a);
                        mb.removeCitizen(b);
                        mb.assignCitizen(a);
                        ma.assignCitizen(b);
                    });
                    CitizenChat.say(level, a, CitizenChat.line(rt.personality(a), "career.swap", b.getName()));
                    SmarterNpc.LOGGER.info("[smarternpc] {} and {} swapped jobs", a.getName(), b.getName());
                    return; // one swap per colony per day
                }
            }
        }
    }

    // ---- the player's answers ----

    public enum Answer
    {
        ENCOURAGE, PLACE, NOTNOW, PAY, LETGO
    }

    public Component answer(final ServerLevel level, final ServerPlayer player, final int colonyId, final int citizenId, final Answer a)
    {
        final IColony colony = com.minecolonies.api.colony.IColonyManager.getInstance().getColonyByWorld(colonyId, level);
        final ICitizenData c = colony == null ? null : colony.getCitizenManager().getCivilian(citizenId);
        if (c == null)
        {
            return Component.literal("No such colonist.");
        }
        final CareerRecord r = record(c);
        final long now = level.getGameTime();
        final Personality p = rt.personality(c);
        switch (a)
        {
            case ENCOURAGE -> {
                adjustGoodwill(c, 0.1, now);
                r.encouragedUntil = now + 48000;
                r.discontentDays = 0;
                CitizenChat.say(level, c, CitizenChat.line(p, "career.encouraged"));
                return Component.literal("You encouraged " + c.getName() + ".");
            }
            case PLACE -> {
                r.promiseUntil = now + Config.PROMISE_TICKS.get();
                r.promiseBroken = false;
                CitizenChat.say(level, c, CitizenChat.line(p, "career.promised", r.calling().label()));
                return Component.literal("You promised " + c.getName() + " a place in " + r.calling().label() + ".");
            }
            case NOTNOW -> {
                adjustGoodwill(c, -0.05, now);
                return Component.literal(c.getName() + " sighs.");
            }
            case PAY -> {
                if (r.noticeUntil <= 0)
                {
                    return Component.literal(c.getName() + " isn't leaving.");
                }
                final Item item = RecruitItems.item(r.noticeItem);
                final ItemStack want = new ItemStack(item, r.noticeCount);
                if (!player.isCreative() && !InventoryUtils.attemptReduceStackInItemHandler(new InvWrapper(player.getInventory()), want, r.noticeCount, true, true))
                {
                    return Component.literal("You need " + r.noticeCount + " " + want.getHoverName().getString() + " to keep " + c.getName() + ".");
                }
                // the payment is destroyed: an item sink, like a recruit fee
                r.noticeUntil = 0;
                r.stage = 0;
                r.discontentDays = 0;
                r.timesRetained++;
                r.retainedSince = now;
                r.retainedUntil = now + Config.RETENTION_TICKS.get();
                if (r.openDecision >= 0)
                {
                    data().careerBrain.ledger().addFeedback(r.openDecision, FeedbackSource.PLAYER, -0.5);
                }
                CitizenChat.say(level, c, CitizenChat.line(p, "career.stays"));
                data().setDirty();
                return Component.literal(c.getName() + " stays, signed on for a while.");
            }
            case LETGO -> {
                if (r.noticeUntil <= 0)
                {
                    return Component.literal(c.getName() + " isn't leaving.");
                }
                leave(colony, level, c, r, true);
                return Component.literal(c.getName() + " has left the job.");
            }
        }
        return Component.empty();
    }

    /**
     * A job change the mod didn't make (the player in the hut GUI, or MineColonies' own auto-hire): accepted as is. If the
     * mod had placed the citizen within the decision window, the player overruled it.
     */
    public void changedByOthers(final ICitizenData c)
    {
        if (!enabled() || c.isChild())
        {
            return;
        }
        final CareerRecord r = record(c);
        final long now = c.getColony().getWorld().getGameTime();
        if (r.placedDecision >= 0 && now - r.placedTick < Config.CAREER_DECISION_TICKS.get())
        {
            data().careerBrain.ledger().addFeedback(r.placedDecision, FeedbackSource.PLAYER, -1.0);
        }
        r.placedDecision = -1;
        r.noticeUntil = 0;
        r.stage = 0;
        r.discontentDays = 0;
        data().setDirty();
    }

    /** Thanks from the player or another colonist (Feature 1) count toward the trade the citizen is at. */
    public void thanked(final ICitizenData c)
    {
        if (enabled())
        {
            record(c).thanksToday++;
        }
    }

    /** A brain feedback click on a career decision. */
    public boolean rate(final long id, final boolean good)
    {
        return data().careerBrain.ledger().addFeedback(id, FeedbackSource.PLAYER, good ? 1.5 : -1.5);
    }

    /** For the command: a short description of a citizen's career. */
    public List<Component> describe(final IColony colony, final ICitizenData c, final boolean truth, final long now)
    {
        final CareerRecord r = record(c);
        refreshPrefs(colony, c, r, now);
        final List<Component> out = new ArrayList<>();
        out.add(Component.literal(c.getName() + ": " + r.role.name().toLowerCase() + (r.job.isEmpty() ? "" : " (" + r.job + ")"))
            .withStyle(ChatFormatting.GOLD));
        if (r.role == Role.APPRENTICE)
        {
            final ICitizenData m = colony.getCitizenManager().getCivilian(r.masterId);
            out.add(Component.literal("  apprentice of " + (m == null ? "?" : m.getName()) + " since day " + r.apprenticeSinceDay
                + ", practised " + r.practiceTicks + " ticks today"));
        }
        final int apprentices = apprenticesOf(colony, c.getId());
        if (apprentices > 0)
        {
            out.add(Component.literal("  teaches " + apprentices + " apprentice(s)"));
        }
        out.add(Component.literal("  calling: " + r.calling().label() + ", personal network trained on " + net(r).days() + " days"));
        final StringBuilder sb = new StringBuilder("  prefers: ");
        final Integer[] order = new Integer[Calling.COUNT];
        for (int i = 0; i < order.length; i++)
        {
            order[i] = i;
        }
        java.util.Arrays.sort(order, (x, y) -> Double.compare(r.prefs[y], r.prefs[x]));
        for (final int i : order)
        {
            sb.append(Calling.values()[i].label()).append(String.format(" %.0f%%", 100 * r.prefs[i]));
            if (r.daysAt[i] > 0)
            {
                sb.append(" (").append(r.daysAt[i]).append("d)");
            }
            sb.append(", ");
        }
        out.add(Component.literal(sb.substring(0, sb.length() - 2)).withStyle(ChatFormatting.GRAY));
        final StringBuilder wk = new StringBuilder("  last days felt: ");
        r.week.forEach(d -> wk.append(String.format("%.0f%% ", 100 * d)));
        out.add(Component.literal(r.week.isEmpty() ? "  no working days yet" : wk.toString()).withStyle(ChatFormatting.GRAY));
        if (r.stage > 0 || r.discontentDays > 0)
        {
            out.add(Component.literal("  discontent: " + r.discontentDays + " days, stage " + r.stage
                + (r.noticeUntil > now ? ", gave notice (price " + r.noticeCount + " " + r.noticeItem + ")" : "")));
        }
        if (r.retainedUntil > now)
        {
            out.add(Component.literal("  paid to stay: " + (r.retainedUntil - now) / 1200 + " min left (" + r.timesRetained + "x)"));
        }
        final List<Map.Entry<Integer, Double>> rel = data().relationships.of(colony.getID(), c.getId());
        if (!rel.isEmpty())
        {
            final StringBuilder rs = new StringBuilder("  closest: ");
            for (int i = 0; i < Math.min(5, rel.size()); i++)
            {
                final ICitizenData o = colony.getCitizenManager().getCivilian(rel.get(i).getKey());
                rs.append(o == null ? "#" + rel.get(i).getKey() : o.getName()).append(String.format(" %.2f, ", rel.get(i).getValue()));
            }
            out.add(Component.literal(rs.substring(0, rs.length() - 2)).withStyle(ChatFormatting.GRAY));
        }
        if (truth)
        {
            final StringBuilder t = new StringBuilder("  true enjoyments: ");
            for (final Calling k : Calling.values())
            {
                t.append(k.label()).append(String.format(" %.0f%%, ", 100 * r.makeup.enjoyment(k)));
            }
            out.add(Component.literal(t.substring(0, t.length() - 2) + String.format("; baseline mood %.0f%%", 100 * r.makeup.baselineMood()))
                .withStyle(ChatFormatting.DARK_PURPLE));
        }
        return out;
    }

    public void resetNet(final ICitizenData c)
    {
        final CareerRecord r = record(c);
        r.net = net(r).reset();
        data().setDirty();
    }

    /** For crews and militia: does this citizen's career currently allow day labor or service? */
    public boolean available(final ICitizenData c)
    {
        final CareerRecord r = record(c);
        return Jobs.jobless(c) && r.noticeUntil == 0;
    }

    @Nullable
    public UUID uuidOf(final ICitizenData c)
    {
        return record(c).uuid;
    }
}
