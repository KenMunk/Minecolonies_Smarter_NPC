package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.brain.Personality;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Colonist-to-colonist text chat. Messages are templates from the lang file (no language model), with
 * wording chosen by the speaker's personality. Players near the speaker see them in normal chat; colonists
 * within talk range "hear" them, which is how needs spread without a board.
 */
public final class CitizenChat
{
    private CitizenChat()
    {
    }

    /** Template key, e.g. "ask" -> smarternpc.chat.ask.{0|1|2} picked by speech style. */
    public static MutableComponent line(final Personality p, final String key, final Object... args)
    {
        return Component.translatable("smarternpc.chat." + key + "." + p.speechStyle(), args);
    }

    /** Sends a line from {@code speaker} to players within hearing range. */
    public static void say(final ServerLevel level, final ICitizenData speaker, final Component message)
    {
        final Optional<AbstractEntityCitizen> entity = speaker.getEntity();
        final int range = Config.PLAYER_HEARING_RANGE.get();
        if (entity.isEmpty() || range <= 0)
        {
            return;
        }
        final Vec3 at = entity.get().position();
        final MutableComponent full = prefix(speaker).append(message);
        for (final ServerPlayer player : level.players())
        {
            if (player.position().distanceToSqr(at) <= (double) range * range)
            {
                player.sendSystemMessage(full);
            }
        }
    }

    public static MutableComponent prefix(final ICitizenData speaker)
    {
        final IBuilding work = speaker.getWorkBuilding();
        final MutableComponent who = Component.literal(speaker.getName()).withStyle(ChatFormatting.GOLD);
        final MutableComponent p = Component.literal("<").append(who);
        if (work != null)
        {
            p.append(Component.literal(" [").withStyle(ChatFormatting.GRAY))
                .append(Component.translatable(work.getBuildingDisplayName()).withStyle(ChatFormatting.GRAY))
                .append(Component.literal("]").withStyle(ChatFormatting.GRAY));
        }
        return p.append(Component.literal("> "));
    }

    /** Colonists (other than the speaker) within talk range of the speaker. */
    public static List<ICitizenData> listeners(final ICitizenData speaker, final List<ICitizenData> colonists)
    {
        final List<ICitizenData> out = new ArrayList<>();
        final Optional<AbstractEntityCitizen> s = speaker.getEntity();
        if (s.isEmpty())
        {
            return out;
        }
        final double r2 = (double) Config.TALK_RANGE.get() * Config.TALK_RANGE.get();
        for (final ICitizenData c : colonists)
        {
            if (c.getId() == speaker.getId())
            {
                continue;
            }
            final Optional<AbstractEntityCitizen> e = c.getEntity();
            if (e.isPresent() && e.get().distanceToSqr(s.get()) <= r2)
            {
                out.add(c);
            }
        }
        return out;
    }

    /** The [Good] [Bad] [Undo] buttons for a decision. */
    public static MutableComponent feedbackButtons(final long decisionId, final boolean canUndo)
    {
        final MutableComponent b = Component.literal(" ");
        b.append(button("Good", ChatFormatting.GREEN, "/smartnpc feedback " + decisionId + " good",
            "Reward this decision (trains the brain)"));
        b.append(Component.literal(" "));
        b.append(button("Bad", ChatFormatting.RED, "/smartnpc feedback " + decisionId + " bad",
            "Penalize this decision (trains the brain)"));
        if (canUndo)
        {
            b.append(Component.literal(" "));
            b.append(button("Undo", ChatFormatting.GOLD, "/smartnpc feedback " + decisionId + " undo",
                "Remove the learned recipe and strongly penalize this decision"));
        }
        return b;
    }

    /** A [Thanks] button that thanks the speaker (builds goodwill). */
    public static MutableComponent thanksButton(final ICitizenData citizen)
    {
        return Component.literal(" ").append(button("Thanks", ChatFormatting.LIGHT_PURPLE, "/smartnpc thank " + citizen.getName(),
            "Thank " + citizen.getName() + ": builds goodwill (happier, more helpful) and rewards their latest decision"));
    }

    private static MutableComponent button(final String label, final ChatFormatting color, final String command, final String hover)
    {
        return Component.literal("[" + label + "]").withStyle(style -> style
            .withColor(color)
            .withBold(true)
            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }
}
