package com.kenmunk.smarternpc;

import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.colony.career.CareerService;
import com.kenmunk.smarternpc.colony.career.Hiring;
import com.kenmunk.smarternpc.data.CrewData;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;

/**
 * Commands for Features 2–4: careers (show, truth, reset, openings, chat-button answers), crews, militia, and the
 * [Good]/[Bad] ratings of the career, contractor and captain brains.
 */
public final class FeatureCommands
{
    private FeatureCommands()
    {
    }

    public static void register(final CommandDispatcher<CommandSourceStack> d)
    {
        d.register(Commands.literal("smartnpc")
            .then(Commands.literal("career")
                .then(Commands.literal("show").then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> show(c, false))))
                .then(Commands.literal("truth").requires(s -> s.hasPermission(2))
                    .then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> show(c, true))))
                .then(Commands.literal("reset").requires(s -> s.hasPermission(2))
                    .then(Commands.argument("name", StringArgumentType.greedyString()).executes(FeatureCommands::reset)))
                .then(Commands.literal("openings").executes(FeatureCommands::openings))
                .then(Commands.literal("answer")
                    .then(Commands.argument("colony", IntegerArgumentType.integer())
                        .then(Commands.argument("citizen", IntegerArgumentType.integer())
                            .then(Commands.argument("answer", StringArgumentType.word()).executes(FeatureCommands::answer))))))
            .then(Commands.literal("rate")
                .then(Commands.argument("brain", StringArgumentType.word())
                    .then(Commands.argument("id", LongArgumentType.longArg(0))
                        .then(Commands.literal("good").executes(c -> rate(c, true)))
                        .then(Commands.literal("bad").executes(c -> rate(c, false))))))
            .then(Commands.literal("crew").executes(FeatureCommands::crews)
                .then(Commands.literal("calloff")
                    .then(Commands.argument("colony", IntegerArgumentType.integer())
                        .then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(FeatureCommands::callOff)))))
            .then(Commands.literal("militia").executes(FeatureCommands::militia)
                .then(Commands.literal("standdown")
                    .then(Commands.argument("colony", IntegerArgumentType.integer()).executes(FeatureCommands::standDown)))));
    }

    private static SmartNpcRuntime rt(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        if (rt == null)
        {
            c.getSource().sendFailure(Component.literal("Smarter NPCs is not running."));
        }
        return rt;
    }

    private static void send(final CommandContext<CommandSourceStack> c, final Component msg)
    {
        c.getSource().sendSuccess(() -> msg, false);
    }

    private static ICitizenData find(final String name)
    {
        final String n = name.trim().toLowerCase(Locale.ROOT);
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            for (final ICitizenData cd : colony.getCitizenManager().getCitizens())
            {
                if (cd.getName().toLowerCase(Locale.ROOT).equals(n))
                {
                    return cd;
                }
            }
        }
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            for (final ICitizenData cd : colony.getCitizenManager().getCitizens())
            {
                if (cd.getName().toLowerCase(Locale.ROOT).startsWith(n))
                {
                    return cd;
                }
            }
        }
        return null;
    }

    private static int show(final CommandContext<CommandSourceStack> c, final boolean truth)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        final ICitizenData cd = find(StringArgumentType.getString(c, "name"));
        if (cd == null)
        {
            c.getSource().sendFailure(Component.literal("No such colonist."));
            return 0;
        }
        for (final Component line : rt.careers().describe(cd.getColony(), cd, truth, c.getSource().getLevel().getGameTime()))
        {
            send(c, line);
        }
        return 1;
    }

    private static int reset(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        final ICitizenData cd = rt == null ? null : find(StringArgumentType.getString(c, "name"));
        if (cd == null)
        {
            c.getSource().sendFailure(Component.literal("No such colonist."));
            return 0;
        }
        rt.careers().resetNet(cd);
        send(c, Component.literal(cd.getName() + "'s preference network is back to its starting weights."));
        return 1;
    }

    private static int openings(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        final long now = c.getSource().getLevel().getGameTime();
        int n = 0;
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            for (final Hiring.Window w : rt.careers().hiring().windows(colony.getID()))
            {
                n++;
                final StringBuilder sb = new StringBuilder();
                w.applicants.keySet().forEach(id -> {
                    final ICitizenData a = colony.getCitizenManager().getCivilian(id);
                    sb.append(a == null ? "#" + id : a.getName()).append(", ");
                });
                send(c, Component.literal(w.job + " at " + w.hut.toShortString() + " (colony " + colony.getID() + "): open "
                    + (now - w.opened) / 20 + "s, " + w.knowers.size() + " know of it, applicants: "
                    + (sb.length() == 0 ? "none" : sb.substring(0, sb.length() - 2)) + (w.released ? " (released to MineColonies)" : "")));
            }
        }
        if (n == 0)
        {
            send(c, Component.literal("No openings. A window opens when a hut that may auto-hire has a free slot and someone is jobless or looking."));
        }
        return 1;
    }

    private static int answer(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        final ServerPlayer player = c.getSource().getPlayer();
        if (rt == null || player == null)
        {
            c.getSource().sendFailure(Component.literal("Players only."));
            return 0;
        }
        final CareerService.Answer a;
        try
        {
            a = CareerService.Answer.valueOf(StringArgumentType.getString(c, "answer").toUpperCase(Locale.ROOT));
        }
        catch (final IllegalArgumentException e)
        {
            c.getSource().sendFailure(Component.literal("Answers: encourage, place, notnow, pay, letgo"));
            return 0;
        }
        send(c, rt.careers().answer(c.getSource().getLevel(), player, IntegerArgumentType.getInteger(c, "colony"),
            IntegerArgumentType.getInteger(c, "citizen"), a));
        return 1;
    }

    private static int rate(final CommandContext<CommandSourceStack> c, final boolean good)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        final long id = LongArgumentType.getLong(c, "id");
        final boolean ok = switch (StringArgumentType.getString(c, "brain"))
        {
            case "career" -> rt.careers().rate(id, good);
            case "crew" -> rt.crews().rate(id, good);
            case "muster" -> rt.militia().rate(id, good);
            default -> false;
        };
        if (ok)
        {
            rt.data().setDirty();
        }
        send(c, Component.literal(ok ? "Noted: decision #" + id + " was " + (good ? "good" : "bad") + "." : "That decision is already closed.")
            .withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        return ok ? 1 : 0;
    }

    private static int crews(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        int n = 0;
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            for (final CrewData.Contract k : rt.crews().contracts(colony.getID()))
            {
                n++;
                final ICitizenData b = colony.getCitizenManager().getCivilian(k.builderId);
                final CrewData.Purse purse = rt.data().crews.purse(colony.getID(), k.hut);
                send(c, Component.literal((b == null ? "?" : b.getName()) + " at " + k.hut.toShortString() + ": " + k.state.name().toLowerCase()
                    + ", " + k.helpers.size() + " hands (" + k.helpers.values().stream().filter(t -> t).count() + " travelers), "
                    + k.wagePerDay() + " " + k.wageItem + "/day, purse " + purse.count + " " + purse.item + ", days " + k.daysWorked
                    + ", paid " + k.itemsPaid + ", ticks saved " + (int) k.ticksSaved).withStyle(ChatFormatting.GOLD));
            }
        }
        if (n == 0)
        {
            send(c, Component.literal("No crews. A builder considers one for a work order of " + Config.LARGE_BUILD_RESOURCES.get()
                + "+ resources once 60% of the materials are in or on the way."));
        }
        send(c, Component.literal(rt.data().crewBrain.describe()).withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int callOff(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        send(c, rt.crews().callOff(c.getSource().getLevel(), IntegerArgumentType.getInteger(c, "colony"), BlockPosArgument.getBlockPos(c, "pos")));
        return 1;
    }

    private static int militia(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            send(c, Component.literal("Colony " + colony.getID() + (colony.getRaiderManager().isRaided() ? " (under attack)" : "")).withStyle(ChatFormatting.GOLD));
            for (final Component line : rt.militia().describe(colony))
            {
                send(c, line);
            }
        }
        return 1;
    }

    private static int standDown(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        send(c, rt.militia().standDownCommand(c.getSource().getLevel(), IntegerArgumentType.getInteger(c, "colony")));
        return 1;
    }
}
