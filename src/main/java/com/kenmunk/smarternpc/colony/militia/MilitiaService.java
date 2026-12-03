package com.kenmunk.smarternpc.colony.militia;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.brain.Candidate;
import com.kenmunk.smarternpc.brain.CandidateScorer;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.brain.MusterFeatures;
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
import com.kenmunk.smarternpc.data.Goodwill;
import com.kenmunk.smarternpc.data.MilitiaData;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICivilianData;
import com.minecolonies.api.colony.IVisitorData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.entity.ai.combat.CombatAIStates;
import com.minecolonies.api.entity.ai.statemachine.states.CitizenAIState;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.entity.mobs.AbstractEntityMinecoloniesMonster;
import com.minecolonies.api.tileentities.AbstractTileEntityRack;
import com.minecolonies.api.util.InventoryUtils;
import com.minecolonies.api.util.Tuple;
import com.minecolonies.core.colony.jobs.JobDruid;
import com.minecolonies.core.colony.jobs.JobKnight;
import com.minecolonies.core.colony.jobs.JobRanger;
import com.minecolonies.core.entity.ai.visitor.EntityAIVisitor;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.minecolonies.core.entity.pathfinding.navigation.EntityNavigationUtils;
import com.minecolonies.core.entity.visitor.VisitorCitizen;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.WeakHashMap;

/**
 * Feature 4: militia. When raiders come, each guard may call up jobless colonists (armed from the warehouse) and enlist
 * travelers as sellswords (captain brain). At stand-down every warehouse weapon rolls once: 70% go back, 30% are lost
 * (destroyed). Everyone who served is owed hazard pay, requested through the request system and destroyed when paid.
 * The dead keep MineColonies' usual handling: a citizen's belongings, weapon included, go to its grave.
 */
public final class MilitiaService
{
    public enum State implements IState
    {
        MILITIA_ARM, MILITIA_RALLY, ENLISTED
    }

    private static final long ARM_TIMEOUT = 1200;

    static final class Member
    {
        final int id;
        final boolean traveler;
        int guardId;
        boolean wounded;
        boolean released;
        long calledTick;

        Member(final int id, final boolean traveler, final int guardId, final long now)
        {
            this.id = id;
            this.traveler = traveler;
            this.guardId = guardId;
            this.calledTick = now;
        }
    }

    static final class Squad
    {
        final int guardId;
        final BlockPos post;
        final int guardType;
        long decisionId = -1;
        int kills;
        int deaths;
        int travelerDeaths;
        int wounded;
        int weaponsLost;
        final List<Integer> fallen = new ArrayList<>();

        Squad(final int guardId, final BlockPos post, final int guardType)
        {
            this.guardId = guardId;
            this.post = post;
            this.guardType = guardType;
        }
    }

    record Issued(ItemStack copy, BlockPos warehouse)
    {
    }

    static final class Muster
    {
        final int colonyId;
        final long started;
        final Map<Integer, Squad> squads = new LinkedHashMap<>();
        final Map<String, Member> members = new LinkedHashMap<>();
        final Map<Integer, Issued> ledger = new HashMap<>();

        Muster(final int colonyId, final long started)
        {
            this.colonyId = colonyId;
            this.started = started;
        }
    }

    private final SmartNpcRuntime rt;
    private final Map<Integer, Muster> musters = new HashMap<>();
    private final Map<EntityCitizen, MilitiaCombatAI> combat = new WeakHashMap<>();
    private final Random random = new Random();

    public MilitiaService(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    public static boolean enabled()
    {
        return Config.ENABLED.get() && Config.MILITIA.get();
    }

    private static String key(final int id, final boolean traveler)
    {
        return (traveler ? "t:" : "c:") + id;
    }

    private MilitiaData data()
    {
        return rt.data().militia;
    }

    // ---- every 20 ticks ----

    public void update(final IColony colony, final ServerLevel level)
    {
        Muster m = musters.get(colony.getID());
        final boolean raided = colony.getRaiderManager().isRaided();
        if (!enabled())
        {
            if (m != null)
            {
                standDown(colony, level, m, "militia switched off");
            }
            return;
        }
        if (raided && m == null)
        {
            m = start(colony, level);
        }
        else if (!raided && m != null)
        {
            standDown(colony, level, m, "the raid is over");
        }
        else if (m != null)
        {
            maintain(colony, m);
        }
        if (level.getGameTime() % 100 < 20)
        {
            settleDebts(colony, level);
        }
    }

    private static int guardType(final ICitizenData g)
    {
        if (g.getJob() instanceof JobKnight)
        {
            return 0;
        }
        if (g.getJob() instanceof JobRanger)
        {
            return 1;
        }
        return g.getJob() instanceof JobDruid ? 2 : -1;
    }

    /** The skills of a guard's trade, for practice XP and combat aptitude. */
    static Skill[] guardSkills(final int guardType)
    {
        return switch (guardType)
        {
            case 1 -> new Skill[] {Skill.Agility, Skill.Adaptability};
            case 2 -> new Skill[] {Skill.Mana, Skill.Knowledge};
            default -> new Skill[] {Skill.Adaptability, Skill.Stamina};
        };
    }

    private Muster start(final IColony colony, final ServerLevel level)
    {
        final Muster m = new Muster(colony.getID(), level.getGameTime());
        musters.put(colony.getID(), m);
        data().record(colony.getID())[0]++;
        for (final ICitizenData g : colony.getCitizenManager().getCitizens())
        {
            final int type = guardType(g);
            if (type < 0 || g.getWorkBuilding() == null || g.getEntity().isEmpty())
            {
                continue;
            }
            try
            {
                decide(colony, level, m, g, type);
            }
            catch (final RuntimeException e)
            {
                SmarterNpc.LOGGER.error("[smarternpc] Muster decision failed for {}", g.getName(), e);
            }
        }
        rt.data().setDirty();
        return m;
    }

    private void decide(final IColony colony, final ServerLevel level, final Muster m, final ICitizenData guard, final int type)
    {
        final long now = level.getGameTime();
        final BlockPos post = guard.getWorkBuilding().getPosition();
        final int range = Config.MUSTER_RANGE.get();
        final Skill[] skills = guardSkills(type);

        // jobless volunteers
        final List<ICitizenData> jobless = new ArrayList<>();
        int joblessTotal = 0;
        int joblessServing = 0;
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            if (!Jobs.jobless(c))
            {
                continue;
            }
            joblessTotal++;
            if (m.members.containsKey(key(c.getId(), false)))
            {
                joblessServing++;
                continue;
            }
            final Optional<AbstractEntityCitizen> e = c.getEntity();
            final BlockPos home = c.getHomeBuilding() != null ? c.getHomeBuilding().getPosition() : e.map(Entity::blockPosition).orElse(null);
            if (e.isEmpty() || home == null || home.distSqr(post) > (double) range * range || e.get().getHealth() < e.get().getMaxHealth() / 2
                || !rt.careers().available(c))
            {
                continue;
            }
            if (willingness(colony, c, guard, raidersNear(colony, home, 24) > 0, now) >= 0.5)
            {
                jobless.add(c);
            }
        }
        jobless.sort(Comparator.comparingDouble((ICitizenData c) -> -Jobs.skillScore(c, skills[0], skills[1])));
        final int weapons = Math.max(0, countWeapons(colony) - m.ledger.size() - pendingArms(m));
        final int shareCap = Math.max(0, (int) Math.floor(Config.MAX_MILITIA_SHARE.get() * joblessTotal) - joblessServing);
        final int jMax = Math.min(jobless.size(), Math.min(weapons, shareCap));

        // traveler sellswords
        final List<IVisitorData> travelers = new ArrayList<>();
        if (Config.TRAVELERS_MAY_ENLIST.get())
        {
            for (final ICivilianData v : colony.getVisitorManager().getCivilianDataMap().values())
            {
                if (v instanceof IVisitorData vd && vd.getEntity().isPresent() && !m.members.containsKey(key(vd.getId(), true))
                    && vd.getEntity().get().blockPosition().distSqr(post) <= (double) range * range && vd.getSaturation() >= 5
                    && vd.getEntity().get().getHealth() >= vd.getEntity().get().getMaxHealth() / 2)
                {
                    travelers.add(vd);
                }
            }
        }
        final int maxPer = Config.MAX_MILITIA_PER_GUARD.get();
        final int tMax = Math.min(travelers.size(), maxPer);

        final Personality p = rt.personality(guard);
        final int[] rec = data().record(colony.getID());
        final double pastDeaths = rec[1] == 0 ? 0 : (double) rec[2] / rec[1];
        final double pastLost = rec[1] == 0 ? 0 : (double) rec[3] / rec[1];
        final double pastUnpaid = rec[0] == 0 ? 0 : (double) rec[4] / rec[0];
        final int raidersAlive = raiders(colony).size();
        final int raidersNear = raidersNear(colony, post, 32);
        int guards = 0;
        int guardsNear = 0;
        for (final ICitizenData g : colony.getCitizenManager().getCitizens())
        {
            if (guardType(g) >= 0)
            {
                guards++;
                if (g.getWorkBuilding() != null && g.getWorkBuilding().getPosition().distSqr(post) <= 32 * 32)
                {
                    guardsNear++;
                }
            }
        }
        final double weaponQuality = Math.min(1, bestWeaponDamage(colony) / 8.0);
        final Stock stock = new Stock(colony);
        final List<Candidate<int[]>> options = new ArrayList<>();
        for (int j = 0; j <= Math.min(jMax, maxPer); j++)
        {
            for (int t = 0; t <= Math.min(tMax, maxPer - j); t++)
            {
                double skill = 0;
                double aff = 0;
                int tiers = 0;
                int pay = 0;
                for (int i = 0; i < j; i++)
                {
                    final ICitizenData c = jobless.get(i);
                    skill += Jobs.skillScore(c, skills[0], skills[1]) / 150.0;
                    aff += rt.data().relationships.get(colony.getID(), c.getId(), guard.getId());
                    final int tier = Pricing.tierForLevel(c.getCitizenSkillHandler().getLevel(skills[0]));
                    tiers += tier;
                    pay += Pricing.share(tier, Config.HAZARD_PAY_SHARE.get());
                }
                for (int i = 0; i < t; i++)
                {
                    final int tier = travelerTier(travelers.get(i));
                    tiers += tier;
                    pay += Pricing.share(tier, Config.TRAVELER_HAZARD_PAY_SHARE.get());
                }
                final int n = j + t;
                final int meanTier = n == 0 ? 1 : Pricing.clampTier(Math.round((float) tiers / n));
                final MusterFeatures.Facts f = new MusterFeatures.Facts(j, t, maxPer, p, type, guard.getCitizenSkillHandler().getLevel(skills[0]) / 99.0,
                    guard.getEntity().map(e -> e.getHealth() / e.getMaxHealth()).orElse(1f), raidersAlive, raidersNear, guards, guardsNear,
                    j == 0 ? 0 : skill / j, weaponQuality, j == 0 ? 0.5 : aff / j, Math.min(1, Pricing.weight(meanTier, pay) / 4.0),
                    Math.min(1, weapons / 6.0), pastDeaths, pastLost, pastUnpaid, joblessTotal == 0 ? 0 : (double) joblessTotal / Math.max(1,
                    Jobs.adults(colony).size()), 0.5, Math.min(1, travelers.size() / 3.0));
                options.add(new Candidate<>(MusterFeatures.encode(f), MusterFeatures.heuristic(f), new int[] {j, t}));
            }
        }
        if (options.size() <= 1)
        {
            return;
        }
        final CandidateScorer.Selection<int[]> sel = rt.data().musterBrain.select(options, p.temperature());
        final int j = sel.chosen().payload()[0];
        final int t = sel.chosen().payload()[1];
        if (Config.DEBUG_LOG.get())
        {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < options.size(); i++)
            {
                sb.append(String.format("%n    %s jobless %d, travelers %d  h=%.2f score=%.2f p=%.2f", i == sel.index() ? "->" : "  ",
                    options.get(i).payload()[0], options.get(i).payload()[1], options.get(i).heuristic(), sel.scores()[i], sel.probabilities()[i]));
            }
            SmarterNpc.LOGGER.info("[smarternpc] {} decides on militia ({} raiders near):{}", guard.getName(), raidersNear, sb);
        }
        if (j + t == 0)
        {
            return;
        }
        final Squad s = new Squad(guard.getId(), post, type);
        s.decisionId = rt.data().musterBrain.ledger().open(sel.chosen(), sel.chosenProbability(), now,
            Config.HAZARD_PAY_GRACE_TICKS.get() + 3L * 24000L);
        m.squads.put(guard.getId(), s);
        for (int i = 0; i < j; i++)
        {
            final ICitizenData c = jobless.get(i);
            m.members.put(key(c.getId(), false), new Member(c.getId(), false, guard.getId(), now));
            CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), "militia.volunteer", guard.getName()));
        }
        for (int i = 0; i < t; i++)
        {
            final IVisitorData v = travelers.get(i);
            m.members.put(key(v.getId(), true), new Member(v.getId(), true, guard.getId(), now));
            final int price = Pricing.share(travelerTier(v), Config.TRAVELER_HAZARD_PAY_SHARE.get());
            CitizenChat.say(level, v, CitizenChat.line(rt.personality(v), "militia.enlist", price));
        }
        data().record(colony.getID())[1] += j + t;
        CitizenChat.say(level, guard, CitizenChat.line(p, "militia.call", j, t).append(buttons(colony.getID(), s.decisionId)));
        SmarterNpc.LOGGER.info("[smarternpc] {} calls up {} jobless and {} travelers", guard.getName(), j, t);
    }

    private static int travelerTier(final IVisitorData v)
    {
        final ItemStack cost = v.getRecruitCost();
        return cost == null || cost.isEmpty() ? 5 : RecruitItems.tierOf(cost.getItem());
    }

    private double willingness(final IColony colony, final ICitizenData c, final ICitizenData guard, final boolean raidersNearHome, final long now)
    {
        final Personality p = rt.personality(c);
        final Goodwill g = rt.data().goodwill.get(com.kenmunk.smarternpc.data.SmartNpcData.citizenKey(colony.getID(), c.getId()));
        return 0.35 * p.helpfulness() + 0.25 * (1 - p.conservatism()) + 0.20 * rt.data().relationships.get(colony.getID(), c.getId(), guard.getId())
            + (raidersNearHome ? 0.20 : 0) + 0.10 * (g == null ? 0 : g.current(now));
    }

    private MutableComponent buttons(final int colonyId, final long decisionId)
    {
        return CareerService.feedback("muster", decisionId).append(" ").append(CareerService.button("Stand down", ChatFormatting.GOLD,
            "/smartnpc militia standdown " + colonyId, "End the muster now. Weapons go back (each may be lost); hazard pay is still owed."));
    }

    private int pendingArms(final Muster m)
    {
        int n = 0;
        for (final Member mem : m.members.values())
        {
            if (!mem.traveler && !mem.released && !m.ledger.containsKey(mem.id))
            {
                n++;
            }
        }
        return n;
    }

    // ---- raiders ----

    private static List<Entity> raiders(final IColony colony)
    {
        final List<Entity> out = new ArrayList<>();
        for (final var e : colony.getEventManager().getEvents().values())
        {
            if (e instanceof com.minecolonies.api.colony.colonyEvents.IColonyRaidEvent raid)
            {
                for (final Entity x : raid.getEntities())
                {
                    if (x != null && x.isAlive())
                    {
                        out.add(x);
                    }
                }
            }
        }
        return out;
    }

    private static int raidersNear(final IColony colony, final BlockPos pos, final int r)
    {
        int n = 0;
        for (final Entity e : raiders(colony))
        {
            if (e.blockPosition().distSqr(pos) <= (double) r * r)
            {
                n++;
            }
        }
        return n;
    }

    // ---- weapons ----

    static boolean isWeapon(final ItemStack s)
    {
        return !s.isEmpty() && (s.getItem() instanceof SwordItem || s.getItem() instanceof AxeItem);
    }

    static double damage(final ItemStack s)
    {
        double d = 0;
        final ItemAttributeModifiers mods = s.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        for (final ItemAttributeModifiers.Entry e : mods.modifiers())
        {
            if (e.attribute().value() == Attributes.ATTACK_DAMAGE.value())
            {
                d += e.modifier().amount();
            }
        }
        return d;
    }

    private static int countWeapons(final IColony colony)
    {
        int n = 0;
        for (final IWareHouse wh : colony.getServerBuildingManager().getWareHouses())
        {
            if (wh.getTileEntity() == null)
            {
                continue;
            }
            for (final Tuple<ItemStack, BlockPos> t : wh.getTileEntity().getMatchingItemStacksInWarehouse(MilitiaService::isWeapon))
            {
                n += t.getA().getCount();
            }
        }
        return n;
    }

    private static double bestWeaponDamage(final IColony colony)
    {
        double best = 0;
        for (final IWareHouse wh : colony.getServerBuildingManager().getWareHouses())
        {
            if (wh.getTileEntity() == null)
            {
                continue;
            }
            for (final Tuple<ItemStack, BlockPos> t : wh.getTileEntity().getMatchingItemStacksInWarehouse(MilitiaService::isWeapon))
            {
                best = Math.max(best, damage(t.getA()));
            }
        }
        return best;
    }

    @Nullable
    private static IWareHouse nearestWarehouse(final IColony colony, final BlockPos from)
    {
        IWareHouse best = null;
        double bestD = Double.MAX_VALUE;
        for (final IWareHouse wh : colony.getServerBuildingManager().getWareHouses())
        {
            final double d = wh.getPosition().distSqr(from);
            if (d < bestD)
            {
                bestD = d;
                best = wh;
            }
        }
        return best;
    }

    /** Takes the best weapon out of a warehouse rack. */
    private static ItemStack withdraw(final ServerLevel level, final IWareHouse wh)
    {
        if (wh.getTileEntity() == null)
        {
            return ItemStack.EMPTY;
        }
        Tuple<ItemStack, BlockPos> best = null;
        for (final Tuple<ItemStack, BlockPos> t : wh.getTileEntity().getMatchingItemStacksInWarehouse(MilitiaService::isWeapon))
        {
            if (best == null || damage(t.getA()) > damage(best.getA()))
            {
                best = t;
            }
        }
        if (best == null)
        {
            return ItemStack.EMPTY;
        }
        final BlockEntity be = level.getBlockEntity(best.getB());
        if (!(be instanceof AbstractTileEntityRack rack))
        {
            return ItemStack.EMPTY;
        }
        final IItemHandlerModifiable inv = rack.getInventory();
        for (int slot = 0; slot < inv.getSlots(); slot++)
        {
            final ItemStack s = inv.getStackInSlot(slot);
            if (ItemStack.isSameItemSameComponents(s, best.getA()))
            {
                return inv.extractItem(slot, 1, false);
            }
        }
        return ItemStack.EMPTY;
    }

    // ---- members ----

    @Nullable
    private Member member(final ICivilianData d)
    {
        final Muster m = musters.get(d.getColony().getID());
        return m == null ? null : m.members.get(key(d.getId(), d instanceof IVisitorData));
    }

    /** Called up, enlisted, and still serving. */
    public boolean serving(final ICivilianData d)
    {
        final Member mem = d == null ? null : member(d);
        return mem != null && !mem.released;
    }

    private void maintain(final IColony colony, final Muster m)
    {
        for (final Member mem : m.members.values())
        {
            if (mem.released)
            {
                continue;
            }
            final ICitizenData guard = colony.getCitizenManager().getCivilian(mem.guardId);
            if (guard == null || guard.getEntity().isEmpty() || guardType(guard) < 0)
            {
                // the guard fell: join the nearest guard who still has room, or go home
                Squad best = null;
                for (final Squad s : m.squads.values())
                {
                    final ICitizenData g = colony.getCitizenManager().getCivilian(s.guardId);
                    if (g != null && g.getEntity().isPresent() && s.guardId != mem.guardId
                        && m.members.values().stream().filter(x -> !x.released && x.guardId == s.guardId).count() < Config.MAX_MILITIA_PER_GUARD.get())
                    {
                        best = s;
                        break;
                    }
                }
                if (best != null)
                {
                    mem.guardId = best.guardId;
                }
                else
                {
                    mem.released = true;
                }
            }
        }
    }

    @Nullable
    private static AbstractEntityCitizen guardEntity(final ICivilianData d, final Member mem)
    {
        final ICitizenData g = d.getColony().getCitizenManager().getCivilian(mem.guardId);
        return g == null ? null : g.getEntity().orElse(null);
    }

    /** For the combat AI: is the target within the leash of the member's guard? */
    static boolean withinLeash(final EntityCitizen user, final LivingEntity target)
    {
        final SmartNpcRuntime r = SmartNpcRuntime.get();
        final ICitizenData d = user.getCitizenData();
        final Member mem = r == null || d == null ? null : r.militia().member(d);
        if (mem == null || mem.released)
        {
            return false;
        }
        final AbstractEntityCitizen g = guardEntity(d, mem);
        final int leash = Config.MILITIA_LEASH.get();
        return g == null ? user.distanceToSqr(target) <= (double) leash * leash : g.distanceToSqr(target) <= (double) leash * leash;
    }

    /** For the combat AI: a serving member holding its warehouse weapon. */
    static boolean armed(final EntityCitizen user)
    {
        final SmartNpcRuntime r = SmartNpcRuntime.get();
        final ICitizenData d = user.getCitizenData();
        if (r == null || d == null)
        {
            return false;
        }
        final Muster m = r.militia().musters.get(d.getColony().getID());
        return m != null && r.militia().serving(d) && m.ledger.containsKey(d.getId());
    }

    // ---- the jobless militia's AI ----

    /** The muster pulls a member out of hiding: an EVENT-priority check, like MineColonies' own decideAiTask. */
    public boolean needsMuster(final EntityCitizen e)
    {
        final ICitizenData d = e.getCitizenData();
        if (d == null || !enabled())
        {
            return false;
        }
        final Member mem = member(d);
        if (mem == null || mem.released || mem.traveler || mem.wounded || e.getHealth() < e.getMaxHealth() * 0.4f)
        {
            return false;
        }
        final IState s = e.getCitizenAI().getState();
        return s != State.MILITIA_ARM && s != State.MILITIA_RALLY && s != CombatAIStates.NO_TARGET && s != CombatAIStates.ATTACKING
            && s != CitizenAIState.FLEE;
    }

    public IState tickArm(final EntityCitizen e)
    {
        final ICitizenData d = e.getCitizenData();
        final Member mem = d == null ? null : member(d);
        final Muster m = d == null ? null : musters.get(d.getColony().getID());
        if (mem == null || m == null || mem.released)
        {
            return CitizenAIState.IDLE;
        }
        if (m.ledger.containsKey(d.getId()))
        {
            return State.MILITIA_RALLY;
        }
        final ServerLevel level = (ServerLevel) e.level();
        final IWareHouse wh = nearestWarehouse(d.getColony(), e.blockPosition());
        if (wh == null || level.getGameTime() - mem.calledTick > ARM_TIMEOUT)
        {
            release(level, d, mem, "militia.no_weapon");
            return CitizenAIState.IDLE;
        }
        if (e.blockPosition().distSqr(wh.getPosition()) > 25)
        {
            EntityNavigationUtils.walkToPos(e, wh.getPosition(), 3, false);
            return State.MILITIA_ARM;
        }
        final ItemStack weapon = withdraw(level, wh);
        if (weapon.isEmpty())
        {
            release(level, d, mem, "militia.no_weapon");
            return CitizenAIState.IDLE;
        }
        m.ledger.put(d.getId(), new Issued(weapon.copy(), wh.getPosition()));
        if (!InventoryUtils.addItemStackToItemHandler(d.getInventory(), weapon))
        {
            // no room: hold it anyway by swapping it into the first slot
            final ItemStack displaced = d.getInventory().getStackInSlot(0).copy();
            d.getInventory().setStackInSlot(0, weapon);
            if (!displaced.isEmpty())
            {
                level.addFreshEntity(new ItemEntity(level, e.getX(), e.getY(), e.getZ(), displaced));
            }
        }
        final int slot = InventoryUtils.findFirstSlotInItemHandlerWith(d.getInventory(), weapon.getItem());
        if (slot >= 0)
        {
            d.getInventory().setHeldItem(InteractionHand.MAIN_HAND, slot);
        }
        combat.computeIfAbsent(e, x -> new MilitiaCombatAI(x, x.getCitizenAI()));
        return State.MILITIA_RALLY;
    }

    public IState tickRally(final EntityCitizen e)
    {
        final ICitizenData d = e.getCitizenData();
        final Member mem = d == null ? null : member(d);
        if (mem == null || mem.released || !d.getColony().getRaiderManager().isRaided())
        {
            return CitizenAIState.IDLE;
        }
        if (e.getHealth() < e.getMaxHealth() * 0.4f)
        {
            mem.wounded = true;
            final Muster m = musters.get(d.getColony().getID());
            final Squad s = m == null ? null : m.squads.get(mem.guardId);
            if (s != null)
            {
                s.wounded++;
            }
            CitizenChat.say((ServerLevel) e.level(), d, CitizenChat.line(rt.personality(d), "militia.wounded"));
            return CitizenAIState.IDLE;
        }
        final AbstractEntityCitizen g = guardEntity(d, mem);
        if (g == null)
        {
            return State.MILITIA_RALLY; // maintain() reassigns or releases
        }
        if (e.distanceToSqr(g) > 9)
        {
            EntityNavigationUtils.walkToPos(e, g.blockPosition(), 2, false);
        }
        final LivingEntity raider = nearestRaider(e, g);
        if (raider != null && combat.containsKey(e))
        {
            e.getThreatTable().addThreat(raider, 1);
            return CombatAIStates.NO_TARGET;
        }
        return State.MILITIA_RALLY;
    }

    /** No target left in the combat state: back to the guard. */
    public boolean idleInCombat(final EntityCitizen e)
    {
        final ICitizenData d = e.getCitizenData();
        if (d == null || member(d) == null)
        {
            return e.getCitizenAI().getState() == CombatAIStates.NO_TARGET;
        }
        final Member mem = member(d);
        final AbstractEntityCitizen g = guardEntity(d, mem);
        return mem.released || g == null || nearestRaider(e, g) == null;
    }

    @Nullable
    private static LivingEntity nearestRaider(final EntityCitizen e, final AbstractEntityCitizen guard)
    {
        final int leash = Config.MILITIA_LEASH.get();
        LivingEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (final AbstractEntityMinecoloniesMonster r : e.level().getEntitiesOfClass(AbstractEntityMinecoloniesMonster.class,
            guard.getBoundingBox().inflate(leash)))
        {
            if (!r.isAlive())
            {
                continue;
            }
            final double dd = e.distanceToSqr(r);
            if (dd < bestD)
            {
                bestD = dd;
                best = r;
            }
        }
        return best;
    }

    private void release(final ServerLevel level, final ICitizenData d, final Member mem, final String line)
    {
        mem.released = true;
        CitizenChat.say(level, d, CitizenChat.line(rt.personality(d), line));
    }

    // ---- travelers ----

    public boolean needsEnlist(final AbstractEntityCitizen e)
    {
        final ICivilianData d = e.getCitizenData();
        if (!(e instanceof VisitorCitizen v) || d == null || !enabled())
        {
            return false;
        }
        final Member mem = member(d);
        if (mem == null || mem.released || !d.getColony().getRaiderManager().isRaided())
        {
            return false;
        }
        final IState s = v.getEntityStateController().getState();
        return s != State.ENLISTED && s != EntityAIVisitor.VisitorState.COMBAT && v.getTarget() == null;
    }

    public IState tickEnlisted(final AbstractEntityCitizen e)
    {
        final ICivilianData d = e.getCitizenData();
        final Member mem = d == null ? null : member(d);
        if (!(e instanceof VisitorCitizen v) || mem == null || mem.released || !d.getColony().getRaiderManager().isRaided())
        {
            return EntityAIVisitor.VisitorState.IDLE;
        }
        final ICitizenData g = d.getColony().getCitizenManager().getCivilian(mem.guardId);
        final AbstractEntityCitizen ge = g == null ? null : g.getEntity().orElse(null);
        if (ge == null)
        {
            return State.ENLISTED;
        }
        if (v.distanceToSqr(ge) > 9)
        {
            EntityNavigationUtils.walkToPos(v, ge.blockPosition(), 2, false);
        }
        final int leash = Config.MILITIA_LEASH.get();
        for (final AbstractEntityMinecoloniesMonster r : v.level().getEntitiesOfClass(AbstractEntityMinecoloniesMonster.class,
            ge.getBoundingBox().inflate(leash)))
        {
            if (r.isAlive())
            {
                // MineColonies' own traveler combat takes it from here (IDLE → COMBAT on a target)
                v.setTarget(r);
                return EntityAIVisitor.VisitorState.IDLE;
            }
        }
        return State.ENLISTED;
    }

    // ---- deaths and kills ----

    public void onDeath(final LivingEntity dead, final DamageSource source)
    {
        if (dead instanceof AbstractEntityMinecoloniesMonster && source.getEntity() instanceof AbstractEntityCitizen killer && killer.getCitizenData() != null)
        {
            final Member mem = member(killer.getCitizenData());
            final Muster m = musters.get(killer.getCitizenData().getColony().getID());
            if (mem != null && m != null && m.squads.containsKey(mem.guardId))
            {
                m.squads.get(mem.guardId).kills++;
            }
            return;
        }
        if (!(dead instanceof AbstractEntityCitizen ce) || ce.getCitizenData() == null)
        {
            return;
        }
        final ICivilianData d = ce.getCitizenData();
        final Member mem = member(d);
        final Muster m = musters.get(d.getColony().getID());
        if (mem == null || m == null)
        {
            return;
        }
        mem.released = true;
        final Squad s = m.squads.get(mem.guardId);
        if (mem.traveler)
        {
            if (s != null)
            {
                s.travelerDeaths++;
            }
        }
        else
        {
            // MineColonies puts its belongings, the warehouse weapon included, in its grave: no loss roll
            m.ledger.remove(d.getId());
            if (s != null)
            {
                s.deaths++;
                s.fallen.add(d.getId());
            }
            data().record(m.colonyId)[2]++;
        }
        m.members.remove(key(d.getId(), mem.traveler));
        m.members.put(key(d.getId(), mem.traveler) + ":fallen", mem);
    }

    // ---- stand-down ----

    public void standDownAll(final String why)
    {
        for (final Muster m : List.copyOf(musters.values()))
        {
            for (final IColony colony : IColonyManager.getInstance().getAllColonies())
            {
                if (colony.getID() == m.colonyId && colony.getWorld() instanceof ServerLevel level)
                {
                    standDown(colony, level, m, why);
                }
            }
        }
    }

    public Component standDownCommand(final ServerLevel level, final int colonyId)
    {
        final Muster m = musters.get(colonyId);
        final IColony colony = IColonyManager.getInstance().getColonyByWorld(colonyId, level);
        if (m == null || colony == null)
        {
            return Component.literal("No militia under arms there.");
        }
        for (final Squad s : m.squads.values())
        {
            rt.data().musterBrain.ledger().addFeedback(s.decisionId, FeedbackSource.PLAYER, -2.0);
        }
        standDown(colony, level, m, "stood down by the player");
        return Component.literal("The militia stand down. Weapons go back to the warehouse; hazard pay is still owed.");
    }

    private void standDown(final IColony colony, final ServerLevel level, final Muster m, final String why)
    {
        musters.remove(colony.getID());
        final long now = level.getGameTime();
        for (final Member mem : m.members.values())
        {
            if (mem.traveler || colony.getCitizenManager().getCivilian(mem.id) == null)
            {
                continue;
            }
            final ICitizenData d = colony.getCitizenManager().getCivilian(mem.id);
            final Issued issued = m.ledger.remove(mem.id);
            final Squad s = m.squads.get(mem.guardId);
            if (issued != null)
            {
                returnWeapon(colony, level, d, issued, s);
            }
            // a night on the walls: practice and a Guard-calling sample (Feature 2)
            if (s != null && !d.isChild())
            {
                final Skill[] k = guardSkills(s.guardType);
                final double minutes = Math.min(10, (now - mem.calledTick) / 1200.0);
                Practice.award(d, colony.getServerBuildingManager().getBuilding(s.post), k[0], k[1], Config.APPRENTICE_XP_PER_PRACTICE.get() * minutes);
                final double aff = rt.data().relationships.get(colony.getID(), d.getId(), s.guardId);
                rt.careers().servedAs(colony, level, d, k[0], k[1], aff);
                rt.data().relationships.add(colony.getID(), d.getId(), s.guardId, 0.05, level.getDayTime() / 24000L);
            }
        }
        for (final Squad s : m.squads.values())
        {
            final ICitizenData guard = colony.getCitizenManager().getCivilian(s.guardId);
            final MilitiaData.Debt debt = hazardPay(colony, level, m, s, guard);
            final double reward = Math.min(1.0, 0.2 * s.kills) - 1.5 * s.deaths - 0.7 * s.travelerDeaths - 0.1 * s.wounded - 0.1 * s.weaponsLost;
            rt.data().musterBrain.ledger().addFeedback(s.decisionId, FeedbackSource.OUTCOME, reward);
            if (guard != null)
            {
                CitizenChat.say(level, guard, CitizenChat.line(rt.personality(guard), "militia.standdown",
                    debt == null ? Component.literal("-") : Component.literal(debt.total() + " ").append(new ItemStack(RecruitItems.item(debt.item)).getHoverName())));
            }
            if (debt == null)
            {
                rt.data().musterBrain.closeAndLearn(s.decisionId);
            }
        }
        SmarterNpc.LOGGER.info("[smarternpc] Militia of colony {} stand down ({})", colony.getID(), why);
        rt.data().setDirty();
    }

    /** One roll per weapon: 70% back to the warehouse, 30% lost (destroyed). */
    private void returnWeapon(final IColony colony, final ServerLevel level, final ICitizenData d, final Issued issued, @Nullable final Squad s)
    {
        final IItemHandler inv = d.getInventory();
        ItemStack weapon = ItemStack.EMPTY;
        for (int slot = 0; slot < inv.getSlots(); slot++)
        {
            final ItemStack x = inv.getStackInSlot(slot);
            if (!x.isEmpty() && x.getItem() == issued.copy().getItem())
            {
                weapon = inv.extractItem(slot, 1, false);
                break;
            }
        }
        if (weapon.isEmpty())
        {
            return; // broke in the fight
        }
        if (random.nextDouble() < Config.WEAPON_LOSS_CHANCE.get())
        {
            // lost to the black market or someone's collection: destroyed, an item sink
            if (s != null)
            {
                s.weaponsLost++;
            }
            data().record(colony.getID())[3]++;
            CitizenChat.say(level, d, CitizenChat.line(rt.personality(d), "militia.lost", weapon.getHoverName()));
            return;
        }
        final IBuilding wh = colony.getServerBuildingManager().getBuilding(issued.warehouse());
        boolean stored = false;
        if (wh != null)
        {
            for (final IItemHandler h : wh.getHandlers())
            {
                if (InventoryUtils.addItemStackToItemHandler(h, weapon))
                {
                    stored = true;
                    break;
                }
            }
        }
        if (!stored)
        {
            final BlockPos at = issued.warehouse();
            level.addFreshEntity(new ItemEntity(level, at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5, weapon));
        }
    }

    // ---- hazard pay ----

    @Nullable
    private MilitiaData.Debt hazardPay(final IColony colony, final ServerLevel level, final Muster m, final Squad s, @Nullable final ICitizenData guard)
    {
        if (guard == null || guard.getWorkBuilding() == null)
        {
            return null;
        }
        final MilitiaData.Debt debt = new MilitiaData.Debt(colony.getID(), guard.getWorkBuilding().getPosition());
        debt.guardId = guard.getId();
        debt.decisionId = s.decisionId;
        final Skill[] k = guardSkills(s.guardType);
        int tiers = 0;
        int n = 0;
        for (final Member mem : m.members.values())
        {
            if (mem.guardId != s.guardId)
            {
                continue;
            }
            final boolean fallen = s.fallen.contains(mem.id) && !mem.traveler;
            if (mem.traveler)
            {
                final IVisitorData v = colony.getVisitorManager().getVisitor(mem.id);
                final int tier = v == null ? 5 : travelerTier(v);
                if (v != null)
                {
                    debt.members.put(mem.id, Pricing.share(tier, Config.TRAVELER_HAZARD_PAY_SHARE.get()));
                    debt.travelers.add(mem.id);
                    tiers += tier;
                    n++;
                }
                continue;
            }
            final ICitizenData c = colony.getCitizenManager().getCivilian(mem.id);
            final int tier = c == null ? 3 : Pricing.tierForLevel(c.getCitizenSkillHandler().getLevel(k[0]));
            final int pay = Pricing.share(tier, Config.HAZARD_PAY_SHARE.get());
            if (fallen)
            {
                // a death benefit for its family in the colony; nobody to pay without one
                final ICitizenData heir = family(colony, mem.id);
                if (heir != null)
                {
                    debt.families.put(heir.getId(), pay);
                    tiers += tier;
                    n++;
                }
            }
            else if (c != null)
            {
                debt.members.put(mem.id, pay);
                tiers += tier;
                n++;
            }
        }
        if (n == 0)
        {
            return null;
        }
        debt.tier = Pricing.clampTier(Math.round((float) tiers / n));
        final Item item = RecruitItems.pick(debt.tier, new Stock(colony)::inWarehouse);
        debt.item = RecruitItems.id(item);
        debt.request = Wages.request(guard.getWorkBuilding(), guard, item, debt.total());
        debt.dueBy = level.getGameTime() + Config.HAZARD_PAY_GRACE_TICKS.get();
        data().debts.add(debt);
        return debt;
    }

    /** The fallen's next of kin in the colony: partner, then children, then parents. */
    @Nullable
    private static ICitizenData family(final IColony colony, final int fallenId)
    {
        ICitizenData best = null;
        int bestRank = Integer.MAX_VALUE;
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            final int rank;
            if (c.getPartner() != null && c.getPartner().getId() == fallenId)
            {
                rank = 0;
            }
            else if (c.getChildren().contains(fallenId))
            {
                rank = 2;
            }
            else
            {
                final ICitizenData fallen = colony.getCitizenManager().getCivilian(fallenId);
                rank = fallen != null && fallen.getChildren().contains(c.getId()) ? 1 : Integer.MAX_VALUE;
            }
            if (rank < bestRank)
            {
                bestRank = rank;
                best = c;
            }
        }
        return best;
    }

    private void settleDebts(final IColony colony, final ServerLevel level)
    {
        final long now = level.getGameTime();
        for (final MilitiaData.Debt debt : List.copyOf(data().debts))
        {
            if (debt.colonyId != colony.getID())
            {
                continue;
            }
            final IBuilding hut = colony.getServerBuildingManager().getBuilding(debt.guardHut);
            final ICitizenData guard = colony.getCitizenManager().getCivilian(debt.guardId);
            final RequestState st = debt.request == null ? null : Wages.state(colony, debt.request);
            if (hut != null && st != null && Wages.DELIVERED.contains(st))
            {
                // delivered: every member is paid at once, and the items are destroyed (an item sink)
                Wages.collect(hut, guard, RecruitItems.item(debt.item), debt.total(), debt.request);
                paid(colony, level, debt, now);
                data().debts.remove(debt);
                rt.data().musterBrain.ledger().addFeedback(debt.decisionId, FeedbackSource.OUTCOME, -0.05 * Pricing.weight(debt.tier, debt.total()));
                rt.data().musterBrain.closeAndLearn(debt.decisionId);
                if (guard != null)
                {
                    CitizenChat.say(level, guard, CitizenChat.line(rt.personality(guard), "militia.paid"));
                }
            }
            else if (hut == null || st == null || Wages.REFUSED.contains(st) || now > debt.dueBy)
            {
                if (debt.request != null)
                {
                    Wages.cancel(colony, debt.request);
                }
                unpaid(colony, level, debt, guard);
                data().debts.remove(debt);
                data().record(colony.getID())[4]++;
                rt.data().musterBrain.ledger().addFeedback(debt.decisionId, FeedbackSource.OUTCOME, -0.8);
                rt.data().musterBrain.closeAndLearn(debt.decisionId);
            }
        }
    }

    private void paid(final IColony colony, final ServerLevel level, final MilitiaData.Debt debt, final long now)
    {
        for (final int id : debt.members.keySet())
        {
            if (debt.travelers.contains(id))
            {
                final IVisitorData v = colony.getVisitorManager().getVisitor(id);
                if (v != null && v.getRecruitCost() != null && !v.getRecruitCost().isEmpty())
                {
                    final ItemStack cheaper = v.getRecruitCost().copy();
                    cheaper.setCount(Math.max(1, (int) Math.round(cheaper.getCount() * (1 - Config.MILITIA_RECRUIT_DISCOUNT.get()))));
                    v.setRecruitCosts(cheaper);
                }
                continue;
            }
            bumpGoodwill(colony, id, 0.05, now);
        }
        for (final int id : debt.families.keySet())
        {
            bumpGoodwill(colony, id, 0.05, now);
        }
    }

    private void unpaid(final IColony colony, final ServerLevel level, final MilitiaData.Debt debt, @Nullable final ICitizenData guard)
    {
        final long now = level.getGameTime();
        for (final int id : debt.members.keySet())
        {
            if (debt.travelers.contains(id))
            {
                continue;
            }
            bumpGoodwill(colony, id, -0.1, now);
            if (guard != null)
            {
                rt.data().relationships.add(colony.getID(), id, guard.getId(), -0.05, level.getDayTime() / 24000L);
            }
            final ICitizenData c = colony.getCitizenManager().getCivilian(id);
            if (c != null)
            {
                CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), "militia.cheated"));
            }
        }
    }

    private void bumpGoodwill(final IColony colony, final int id, final double delta, final long now)
    {
        final Goodwill g = rt.data().goodwillOf(colony.getID(), id);
        g.value = Math.max(0, Math.min(1, g.current(now) + delta));
    }

    public boolean rate(final long id, final boolean good)
    {
        return rt.data().musterBrain.ledger().addFeedback(id, FeedbackSource.PLAYER, good ? 1.5 : -1.5);
    }

    /** For the command. */
    public List<Component> describe(final IColony colony)
    {
        final List<Component> out = new ArrayList<>();
        final Muster m = musters.get(colony.getID());
        if (m == null)
        {
            out.add(Component.literal("No militia under arms."));
        }
        else
        {
            for (final Squad s : m.squads.values())
            {
                final ICitizenData g = colony.getCitizenManager().getCivilian(s.guardId);
                out.add(Component.literal((g == null ? "a fallen guard" : g.getName()) + ": kills " + s.kills + ", deaths " + s.deaths + "+"
                    + s.travelerDeaths + " travelers, wounded " + s.wounded).withStyle(ChatFormatting.GOLD));
                for (final Member mem : m.members.values())
                {
                    if (mem.guardId == s.guardId)
                    {
                        final ICivilianData d = mem.traveler ? colony.getVisitorManager().getVisitor(mem.id) : colony.getCitizenManager().getCivilian(mem.id);
                        final Issued w = m.ledger.get(mem.id);
                        out.add(Component.literal("  " + (d == null ? "#" + mem.id : d.getName()) + (mem.traveler ? " (traveler)" : "")
                            + (w != null ? ", holds " + w.copy().getHoverName().getString() : "") + (mem.released ? ", released" : "")
                            + (mem.wounded ? ", wounded" : "")));
                    }
                }
            }
        }
        for (final MilitiaData.Debt d : data().debts)
        {
            if (d.colonyId == colony.getID())
            {
                out.add(Component.literal("Hazard pay owed by the post at " + d.guardHut.toShortString() + ": " + d.total() + " " + d.item
                    + (d.families.isEmpty() ? "" : " (incl. death benefits)")).withStyle(ChatFormatting.GRAY));
            }
        }
        final int[] r = data().record(colony.getID());
        out.add(Component.literal("Record: " + r[0] + " musters, " + r[1] + " called, " + r[2] + " died, " + r[3] + " weapons lost, "
            + r[4] + " debts unpaid. " + rt.data().musterBrain.describe()).withStyle(ChatFormatting.GRAY));
        return out;
    }
}
