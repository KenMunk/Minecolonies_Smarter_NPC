package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.brain.Candidate;
import com.kenmunk.smarternpc.brain.CandidateScorer;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.brain.GrievanceFeatures;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.Goodwill;
import com.kenmunk.smarternpc.data.Grievance;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.SignAssignment;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.SignText;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mass demand. When several colonists share a need the player hasn't met (the same item requested by several huts,
 * or one request that others have heard about), it becomes a <b>grievance</b>. Now and then the colonists who share
 * it hold a council: each one decides with the <b>grievance brain</b> (a second network, separate from the
 * craft-or-acquire one) whether to keep waiting, petition, or protest, and the majority carries.
 * <ol>
 *     <li><b>Grumbling</b>: they talk it over among themselves.</li>
 *     <li><b>Petition</b>: a [Petition] sign on the Need Board and a request to the player in chat. Colonists who
 *     read the petition join the cause.</li>
 *     <li><b>Protest</b>: only after a petition, once the need has gone unmet for several sessions (or days):
 *     see {@link ProtestService}.</li>
 * </ol>
 * The player can promise to deliver (it buys time; a broken promise makes things worse), hear them out, or tell a
 * protest to disperse (it costs goodwill). What happens next is the brain's reward: a met need rewards whatever got
 * it met; waiting in vain, dispersal and violence against protesters count against.
 */
public final class GrievanceService
{
    public enum Response
    {
        PROMISE, DISPERSE, HEAR
    }

    private final SmartNpcRuntime rt;

    GrievanceService(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    private SmartNpcData data()
    {
        return rt.data();
    }

    // ---- each colony scan ----

    public void update(final IColony colony, final ServerLevel level)
    {
        final long now = level.getGameTime();
        final Map<String, List<NeedRecord>> unmet = new LinkedHashMap<>();
        for (final NeedRecord n : data().needs.values())
        {
            if (n.colonyId == colony.getID() && n.isActive() && n.atPlayer)
            {
                unmet.computeIfAbsent(n.itemId.isEmpty() ? n.itemName : n.itemId, k -> new ArrayList<>()).add(n);
            }
        }

        // the need went away: resolved
        for (final Grievance g : List.copyOf(data().grievances.values()))
        {
            if (g.colonyId == colony.getID() && g.active() && !unmet.containsKey(g.itemKey))
            {
                resolve(colony, level, g, now);
            }
        }

        // shared needs become (or update) grievances
        for (final Map.Entry<String, List<NeedRecord>> e : unmet.entrySet())
        {
            final Set<Integer> affected = new LinkedHashSet<>();
            final Set<Integer> heard = new LinkedHashSet<>();
            for (final NeedRecord n : e.getValue())
            {
                if (n.requesterCitizenId >= 0)
                {
                    affected.add(n.requesterCitizenId);
                }
                final IBuilding b = colony.getServerBuildingManager().getBuilding(n.requesterBuilding);
                if (b != null)
                {
                    b.getAllAssignedCitizen().forEach(c -> affected.add(c.getId()));
                }
                for (final ICitizenData c : colony.getCitizenManager().getCitizens())
                {
                    if (rt.knowledge().knowsNeed(colony.getID(), c.getId(), n.id))
                    {
                        heard.add(c.getId());
                    }
                }
            }
            heard.removeAll(affected);
            Grievance g = find(colony.getID(), e.getKey());
            if (g == null)
            {
                if (affected.isEmpty() || affected.size() + heard.size() < 2)
                {
                    continue; // not a common need (yet)
                }
                final NeedRecord first = e.getValue().stream().min((a, b) -> Long.compare(a.createdTick, b.createdTick)).orElseThrow();
                g = new Grievance(data().nextGrievanceId++, colony.getID(), e.getKey(), first.itemName, first.createdTick, data().session);
                data().grievances.put(g.id, g);
                SmarterNpc.LOGGER.info("[smarternpc] Grievance #{}: {} colonists share the unmet need for {}", g.id,
                    affected.size() + heard.size(), g.itemName);
            }
            g.affected.addAll(affected);
            g.sympathizers.addAll(heard);
            g.sympathizers.removeAll(g.affected);
        }

        for (final Grievance g : List.copyOf(data().grievances.values()))
        {
            if (g.colonyId != colony.getID() || !g.active())
            {
                continue;
            }
            if (g.stage == Grievance.Stage.PROMISED && now > g.promiseUntil)
            {
                promiseBroken(colony, level, g, now);
            }
            if ((g.stage == Grievance.Stage.GRUMBLING || g.stage == Grievance.Stage.PETITION)
                && now - g.lastCouncilTick >= Config.COUNCIL_INTERVAL_TICKS.get() && now - g.firstTick >= Config.COUNCIL_INTERVAL_TICKS.get())
            {
                council(colony, level, g, now);
            }
        }
        data().setDirty();
    }

    // ---- the council ----

    private void council(final IColony colony, final ServerLevel level, final Grievance g, final long now)
    {
        g.lastCouncilTick = now;
        final List<ICitizenData> present = new ArrayList<>();
        for (final int id : participants(g))
        {
            final ICitizenData c = colony.getCitizenManager().getCivilian(id);
            if (c != null && c.getEntity().isPresent() && !rt.protests().protesting(c))
            {
                present.add(c);
            }
        }
        if (present.size() < 2)
        {
            return;
        }
        // whatever was decided last council hasn't met the need (yet): learn from that, then decide again
        settle(g, false, now);

        final int sessions = Math.max(0, data().session - g.firstSession);
        final double days = (now - g.firstTick) / 24000.0;
        final boolean petitioned = g.stage == Grievance.Stage.PETITION;
        final boolean protestAllowed = Config.PROTESTS.get() && petitioned
            && (sessions >= Config.PROTEST_MIN_SESSIONS.get() || days >= Config.PROTEST_MIN_DAYS.get());
        final boolean playerPresent = ProtestService.targetPlayer(colony, level) != null;
        final int[] record = data().protestRecord.getOrDefault(colony.getID(), new int[] {0, 0});
        final double success = (record[1] + 1.0) / (record[0] + 2.0);
        final int population = Math.max(1, colony.getCitizenManager().getCitizens().size());

        final Map<GrievanceFeatures.Option, List<ICitizenData>> votes = new LinkedHashMap<>();
        final List<Long> protestIds = new ArrayList<>();
        ICitizenData spokesperson = null;
        double maxPressure = -1;
        for (final ICitizenData c : present)
        {
            final Personality p = rt.personality(c);
            final Goodwill gw = data().goodwill.get(SmartNpcData.citizenKey(colony.getID(), c.getId()));
            final double goodwill = gw == null ? 0 : gw.current(now);
            double happiness = 0.5;
            try
            {
                happiness = c.getCitizenHappinessHandler().getHappiness(colony, c) / 10.0;
            }
            catch (final RuntimeException ignored)
            {
                // keep neutral
            }
            final List<Candidate<GrievanceFeatures.Option>> candidates = new ArrayList<>();
            for (final GrievanceFeatures.Option o : GrievanceFeatures.Option.values())
            {
                if (o == GrievanceFeatures.Option.PROTEST && !protestAllowed)
                {
                    continue;
                }
                final GrievanceFeatures.Facts f = new GrievanceFeatures.Facts(o, p, sessions, days, g.shared(),
                    g.shared() / (double) population, g.affected.contains(c.getId()), goodwill, happiness, petitioned, g.protests,
                    g.brokenPromises, success, playerPresent);
                candidates.add(new Candidate<>(GrievanceFeatures.encode(f), GrievanceFeatures.heuristic(f), o));
                if (o == GrievanceFeatures.Option.STAY)
                {
                    final double pressure = GrievanceFeatures.pressure(f);
                    if (g.affected.contains(c.getId()) && pressure > maxPressure)
                    {
                        maxPressure = pressure;
                        spokesperson = c;
                    }
                }
            }
            final CandidateScorer.Selection<GrievanceFeatures.Option> sel = data().grievanceBrain.select(candidates, p.temperature());
            final GrievanceFeatures.Option chosen = sel.chosen().payload();
            final long id = data().grievanceBrain.ledger().open(sel.chosen(), sel.chosenProbability(), now, 48000);
            g.openDecisions.put(id, chosen.name());
            if (chosen == GrievanceFeatures.Option.PROTEST)
            {
                protestIds.add(id);
            }
            votes.computeIfAbsent(chosen, k -> new ArrayList<>()).add(c);
        }
        if (spokesperson == null)
        {
            spokesperson = present.get(0);
        }
        final int stay = votes.getOrDefault(GrievanceFeatures.Option.STAY, List.of()).size();
        final List<ICitizenData> protesters = votes.getOrDefault(GrievanceFeatures.Option.PROTEST, List.of());
        final int petition = votes.getOrDefault(GrievanceFeatures.Option.PETITION, List.of()).size();
        SmarterNpc.LOGGER.info("[smarternpc] Council on grievance #{} ({}; {} sessions, {} days, {} share it): {} wait, {} petition, {} protest",
            g.id, g.itemName, sessions, String.format("%.1f", days), g.shared(), stay, petition, protesters.size());

        CitizenChat.say(level, spokesperson, CitizenChat.line(rt.personality(spokesperson), "council", g.itemName, g.shared()));

        if (protesters.size() >= Config.PROTEST_MIN_PARTICIPANTS.get() && protesters.size() * 2 > present.size())
        {
            g.protestDecisions.clear();
            g.protestDecisions.addAll(protestIds);
            if (rt.protests().start(colony, level, g, protesters))
            {
                g.protests++;
                g.stage = Grievance.Stage.PROTEST;
                g.stageTick = now;
                record[0]++;
                data().protestRecord.put(colony.getID(), record);
                return;
            }
            // nobody to protest to right now: keep the petition up
        }
        if (petition + protesters.size() >= Math.max(2, (present.size() + 1) / 2))
        {
            petition(colony, level, g, spokesperson, now);
        }
        else
        {
            CitizenChat.say(level, present.get(present.size() - 1), CitizenChat.line(rt.personality(present.get(present.size() - 1)), "grumble", g.itemName));
        }
    }

    private void petition(final IColony colony, final ServerLevel level, final Grievance g, final ICitizenData spokesperson, final long now)
    {
        if (g.stage != Grievance.Stage.PETITION)
        {
            g.stage = Grievance.Stage.PETITION;
            g.stageTick = now;
        }
        final BoardRecord board = BoardService.nearestBoard(data(), colony.getID(), BoardService.dim(level),
            spokesperson.getEntity().map(e -> e.blockPosition()).orElse(colony.getCenter()));
        if (board != null && !BoardService.postPetition(level, board, g, petitionSign(g), data(), spokesperson))
        {
            // no room: the spokesperson walks over and puts up a sign of its own
            rt.visits().postLater(spokesperson, board, lvl -> BoardService.postPetition(lvl, board, g, petitionSign(g), data(), spokesperson));
        }
        final MutableComponent ask = CitizenChat.prefix(spokesperson)
            .append(CitizenChat.line(rt.personality(spokesperson), "petition", g.shared(), g.itemName)).append(buttons(g));
        for (final ServerPlayer p : level.players())
        {
            if (colony.getPermissions().isColonyMember(p))
            {
                p.sendSystemMessage(ask);
            }
        }
    }

    // ---- outcomes ----

    private void resolve(final IColony colony, final ServerLevel level, final Grievance g, final long now)
    {
        final boolean protested = g.stage == Grievance.Stage.PROTEST || rt.protests().isProtest(g.id);
        final boolean spokeUp = g.stage != Grievance.Stage.GRUMBLING;
        if (rt.protests().isProtest(g.id))
        {
            rt.protests().end(level, g.id, "need met");
        }
        if (g.protests > 0)
        {
            final int[] record = data().protestRecord.getOrDefault(colony.getID(), new int[] {0, 0});
            record[1]++;
            data().protestRecord.put(colony.getID(), record);
        }
        settle(g, true, now);
        g.stage = Grievance.Stage.RESOLVED;
        g.resolvedTick = now;
        if (g.signPos != null)
        {
            BoardService.clearSlot(level, data(), g.signPos);
        }
        final ICitizenData voice = firstPresent(colony, g);
        if (voice != null && (protested || spokeUp || g.protests > 0))
        {
            CitizenChat.say(level, voice, CitizenChat.line(rt.personality(voice), "met", g.itemName));
        }
        SmarterNpc.LOGGER.info("[smarternpc] Grievance #{} ({}) resolved after {} protest(s)", g.id, g.itemName, g.protests);
    }

    /**
     * Rewards (and closes) the open decisions. {@code met}: the need has been met.
     */
    private void settle(final Grievance g, final boolean met, final long now)
    {
        final int sessions = Math.max(0, data().session - g.firstSession);
        for (final Map.Entry<Long, String> e : g.openDecisions.entrySet())
        {
            final double reward = switch (GrievanceFeatures.Option.valueOf(e.getValue()))
            {
                case STAY -> met ? 0.3 : -0.15 - 0.1 * Math.min(2, sessions);
                case PETITION -> met ? 0.5 : -0.05;
                case PROTEST -> met ? 0.7 : -0.25; // protesting costs the colony a day's work
            };
            data().grievanceBrain.ledger().addFeedback(e.getKey(), FeedbackSource.OUTCOME, reward);
            data().grievanceBrain.closeAndLearn(e.getKey());
        }
        g.openDecisions.clear();
        if (met)
        {
            g.protestDecisions.clear();
        }
    }

    /** The protest ended without the need being met. */
    public void protestEnded(final IColony colony, final ServerLevel level, final Grievance g, final String why)
    {
        rt.protests().end(level, g.id, why);
        if (g.stage == Grievance.Stage.PROTEST)
        {
            g.stage = Grievance.Stage.PETITION;
            g.stageTick = level.getGameTime();
        }
        final ICitizenData voice = firstPresent(colony, g);
        if (voice != null)
        {
            CitizenChat.say(level, voice, CitizenChat.line(rt.personality(voice), "goinghome", g.itemName));
        }
        data().setDirty();
    }

    private void promiseBroken(final IColony colony, final ServerLevel level, final Grievance g, final long now)
    {
        g.brokenPromises++;
        g.stage = Grievance.Stage.PETITION;
        g.stageTick = now;
        g.lastCouncilTick = Long.MIN_VALUE / 2; // talk it over right away
        adjustGoodwill(colony, g, -0.15, now);
        final ICitizenData voice = firstPresent(colony, g);
        if (voice != null)
        {
            CitizenChat.say(level, voice, CitizenChat.line(rt.personality(voice), "broken", g.itemName));
        }
        SmarterNpc.LOGGER.info("[smarternpc] Promise about grievance #{} ({}) broken ({} so far)", g.id, g.itemName, g.brokenPromises);
    }

    // ---- the player's answer ----

    public Component respond(final ServerLevel level, final ServerPlayer player, final int id, final Response response)
    {
        final Grievance g = data().grievances.get(id);
        final IColony colony = g == null ? null : IColonyManager.getInstance().getColonyByWorld(g.colonyId, level);
        if (colony == null || !g.active())
        {
            return Component.literal("No open grievance #" + id + ".").withStyle(ChatFormatting.YELLOW);
        }
        final long now = level.getGameTime();
        if (response == Response.HEAR)
        {
            return describe(colony, g, now);
        }
        if (!colony.getPermissions().isColonyMember(player))
        {
            return Component.literal("Only colony members can answer.").withStyle(ChatFormatting.RED);
        }
        final ICitizenData voice = firstPresent(colony, g);
        if (response == Response.PROMISE)
        {
            for (final long d : g.protestDecisions)
            {
                data().grievanceBrain.ledger().addFeedback(d, FeedbackSource.PLAYER, 0.3); // they were heard
            }
            if (rt.protests().isProtest(g.id))
            {
                rt.protests().end(level, g.id, "promise");
            }
            g.stage = Grievance.Stage.PROMISED;
            g.stageTick = now;
            g.promiseUntil = now + Config.PROMISE_TICKS.get();
            if (voice != null)
            {
                CitizenChat.say(level, voice, CitizenChat.line(rt.personality(voice), "promised", g.itemName));
            }
            data().setDirty();
            return Component.literal("You promised to deliver " + g.itemName + " within " + Config.PROMISE_TICKS.get() / 1200
                + " min. Keep it, or it will count against you.").withStyle(ChatFormatting.GOLD);
        }
        // DISPERSE
        if (!rt.protests().isProtest(g.id))
        {
            return Component.literal("There's no protest to disperse.").withStyle(ChatFormatting.YELLOW);
        }
        for (final long d : g.protestDecisions)
        {
            data().grievanceBrain.ledger().addFeedback(d, FeedbackSource.PLAYER, -0.5);
        }
        adjustGoodwill(colony, g, -0.2, now);
        protestEnded(colony, level, g, "dispersed");
        if (voice != null)
        {
            CitizenChat.say(level, voice, CitizenChat.line(rt.personality(voice), "dispersed", g.itemName));
        }
        return Component.literal("The crowd disperses, grudgingly.").withStyle(ChatFormatting.GRAY);
    }

    /** A player hurt a protester: the protest breaks up, and the colony remembers. */
    public void violence(final ServerLevel level, final ICitizenData victim, final ServerPlayer attacker)
    {
        final int gid = rt.protests().grievanceOf(victim);
        final Grievance g = data().grievances.get(gid);
        final IColony colony = victim.getColony();
        if (g == null)
        {
            return;
        }
        for (final long d : g.protestDecisions)
        {
            data().grievanceBrain.ledger().addFeedback(d, FeedbackSource.PLAYER, -1.0);
        }
        adjustGoodwill(colony, g, -0.4, level.getGameTime());
        CitizenChat.say(level, victim, CitizenChat.line(rt.personality(victim), "violence", attacker.getName().getString()));
        protestEnded(colony, level, g, "violence");
        SmarterNpc.LOGGER.info("[smarternpc] {} hurt protester {}; protest over grievance #{} broke up", attacker.getName().getString(),
            victim.getName(), g.id);
    }

    // ---- text ----

    public static MutableComponent buttons(final Grievance g)
    {
        return Component.literal(" ")
            .append(button("Promise", ChatFormatting.GOLD, "/smartnpc grievance " + g.id + " promise",
                "Promise to deliver " + g.itemName + " soon. Buys time; a broken promise makes things worse."))
            .append(Component.literal(" "))
            .append(button("Hear them out", ChatFormatting.AQUA, "/smartnpc grievance " + g.id + " hear", "Who wants what, and for how long"))
            .append(Component.literal(" "))
            .append(button("Disperse", ChatFormatting.RED, "/smartnpc grievance " + g.id + " disperse",
                "Tell a protest to go home. Costs goodwill."));
    }

    private static MutableComponent button(final String label, final ChatFormatting color, final String command, final String hover)
    {
        return Component.literal("[" + label + "]").withStyle(s -> s.withColor(color).withBold(true)
            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    public Component describe(@Nullable final IColony colony, final Grievance g, final long now)
    {
        final List<String> names = new ArrayList<>();
        for (final int id : g.affected)
        {
            final ICitizenData c = colony == null ? null : colony.getCitizenManager().getCivilian(id);
            if (c != null)
            {
                names.add(c.getName());
            }
        }
        final MutableComponent m = Component.literal("[Grievance #" + g.id + "] ").withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD)
            .append(Component.literal(g.itemName + ": " + g.stage.name().toLowerCase() + ", unmet " + String.format("%.1f", (now - g.firstTick) / 24000.0)
                + " days / " + Math.max(0, data().session - g.firstSession) + " sessions, shared by " + g.shared()
                + (names.isEmpty() ? "" : " (asked: " + String.join(", ", names) + ")")
                + (g.protests > 0 ? ", " + g.protests + " protest(s)" : "")
                + (g.brokenPromises > 0 ? ", " + g.brokenPromises + " broken promise(s)" : "")
                + (g.stage == Grievance.Stage.PROMISED ? ", promise ends in " + Math.max(0, g.promiseUntil - now) / 1200 + " min" : ""))
                .withStyle(ChatFormatting.WHITE));
        return m;
    }

    static SignText petitionSign(final Grievance g)
    {
        SignText text = new SignText().setColor(DyeColor.BLACK);
        text = text.setMessage(0, Component.literal("[Petition]").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.BOLD));
        text = text.setMessage(1, Component.literal("We need"));
        text = text.setMessage(2, Component.literal(com.kenmunk.smarternpc.board.SignTexts.fit(g.itemName, com.kenmunk.smarternpc.board.SignTexts.LINE_CHARS)));
        return text.setMessage(3, Component.literal(g.shared() + " signed").withStyle(ChatFormatting.DARK_GRAY));
    }

    // ---- helpers ----

    /** A colonist read the petition on the board: it joins the cause. */
    public void readPetition(final ICitizenData reader, final SignAssignment a)
    {
        final Grievance g = data().grievances.get(a.needId());
        if (g != null && g.active() && !g.affected.contains(reader.getId()) && g.sympathizers.add(reader.getId()))
        {
            data().setDirty();
        }
    }

    private void adjustGoodwill(final IColony colony, final Grievance g, final double delta, final long now)
    {
        for (final int id : participants(g))
        {
            final Goodwill gw = data().goodwillOf(colony.getID(), id);
            gw.current(now);
            gw.value = Math.max(0, Math.min(1, gw.value + delta));
        }
        data().setDirty();
    }

    private static Set<Integer> participants(final Grievance g)
    {
        final Set<Integer> all = new LinkedHashSet<>(g.affected);
        all.addAll(g.sympathizers);
        return all;
    }

    @Nullable
    private ICitizenData firstPresent(final IColony colony, final Grievance g)
    {
        for (final int id : participants(g))
        {
            final ICitizenData c = colony.getCitizenManager().getCivilian(id);
            if (c != null && c.getEntity().isPresent())
            {
                return c;
            }
        }
        return null;
    }

    @Nullable
    private Grievance find(final int colonyId, final String key)
    {
        for (final Grievance g : data().grievances.values())
        {
            if (g.colonyId == colonyId && g.active() && g.itemKey.equals(key))
            {
                return g;
            }
        }
        return null;
    }
}
