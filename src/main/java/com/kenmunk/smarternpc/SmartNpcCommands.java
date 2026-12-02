package com.kenmunk.smarternpc;

import com.kenmunk.smarternpc.colony.DecisionService;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.kenmunk.smarternpc.data.LearnedRecipe;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.NoteRecord;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * /smartnpc status | needs | notes | citizen &lt;name&gt; | feedback &lt;id&gt; good|bad|undo | scan | brain info|reset
 */
public final class SmartNpcCommands
{
    private SmartNpcCommands()
    {
    }

    public static void register(final CommandDispatcher<CommandSourceStack> d)
    {
        d.register(Commands.literal("smartnpc")
            .then(Commands.literal("status").executes(SmartNpcCommands::status))
            .then(Commands.literal("needs").executes(SmartNpcCommands::needs))
            .then(Commands.literal("notes").executes(SmartNpcCommands::notes))
            .then(Commands.literal("citizen")
                .then(Commands.argument("name", StringArgumentType.greedyString()).executes(SmartNpcCommands::citizen)))
            .then(Commands.literal("feedback")
                .then(Commands.argument("id", LongArgumentType.longArg(1))
                    .then(Commands.literal("good").executes(c -> feedback(c, DecisionService.PlayerVerdict.GOOD)))
                    .then(Commands.literal("bad").executes(c -> feedback(c, DecisionService.PlayerVerdict.BAD)))
                    .then(Commands.literal("undo").executes(c -> feedback(c, DecisionService.PlayerVerdict.UNDO)))))
            .then(Commands.literal("scan").requires(s -> s.hasPermission(2)).executes(SmartNpcCommands::scan))
            .then(Commands.literal("brain")
                .then(Commands.literal("info").executes(SmartNpcCommands::brainInfo))
                .then(Commands.literal("reset").requires(s -> s.hasPermission(2)).executes(SmartNpcCommands::brainReset))));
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

    private static int status(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        final SmartNpcData data = rt.data();
        final long active = data.needs.values().stream().filter(NeedRecord::isActive).count();
        final long open = data.decisions.values().stream().filter(d -> !d.closed).count();
        send(c, Component.literal("Smarter NPCs").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        send(c, Component.literal("Enabled: " + Config.ENABLED.get() + ", colonies: " + IColonyManager.getInstance().getAllColonies().size()));
        send(c, Component.literal("Needs: " + active + " active / " + data.needs.size() + " tracked; decisions: " + open + " open / " + data.decisions.size()));
        send(c, Component.literal("Boards: " + data.boards.size() + ", pending board visits: " + rt.visits().pendingCount()));
        for (final BoardRecord b : data.boards.values())
        {
            send(c, Component.literal("  board at " + b.anchor.toShortString() + " (colony " + b.colonyId + "): "
                + b.slots.size() + " slots, " + b.assignments.size() + " in use").withStyle(ChatFormatting.GRAY));
        }
        if (data.boards.isEmpty())
        {
            send(c, Component.literal("  No board yet: place a sign reading [Need Board] in your colony, with blank signs within "
                + Config.BOARD_SLOT_RADIUS.get() + " blocks of it.").withStyle(ChatFormatting.YELLOW));
        }
        send(c, Component.literal("Brain: " + data.brain.describe()).withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int needs(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        final long now = c.getSource().getLevel().getGameTime();
        if (rt.data().needs.isEmpty())
        {
            send(c, Component.literal("No needs tracked. Needs appear when a MineColonies request reaches you (the player)."));
        }
        for (final NeedRecord n : rt.data().needs.values())
        {
            final MutableComponent line = Component.literal("#" + n.id + " " + n.count + "x " + n.itemName + " for " + n.requesterName
                + " [" + n.state + (n.isActive() ? (n.atPlayer ? ", at player" : ", in colony") : "") + "]"
                + (n.claimedBy.isEmpty() ? "" : " claimed by " + n.claimedBy)
                + (n.signPos != null ? " sign@" + n.signPos.toShortString() : "")
                + " age " + (now - n.createdTick) / 1200 + "m");
            send(c, line.withStyle(n.isActive() ? ChatFormatting.WHITE : ChatFormatting.GRAY));
            for (final DecisionRecord d : rt.data().decisions.values())
            {
                if (d.needId == n.id)
                {
                    send(c, Component.literal("    decision #" + d.id + " " + d.citizenName + ": "
                        + (d.learn ? "LEARN " + d.recipeName : "DEFER") + (d.helper ? " (helper)" : "")
                        + (d.closed ? " closed" : " open") + (d.undone ? " undone" : "")).withStyle(ChatFormatting.GRAY));
                }
            }
        }
        return 1;
    }

    private static int notes(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        if (rt.data().notes.isEmpty())
        {
            send(c, Component.literal("No experiment notes yet."));
        }
        for (final NoteRecord n : rt.data().notes.values())
        {
            send(c, Component.literal(n.pageText() + (n.written ? "" : "  (not written yet: no book and quill)"))
                .withStyle(n.kind == NoteRecord.Kind.LEAD ? ChatFormatting.AQUA : n.outcome < 0 ? ChatFormatting.RED
                    : n.outcome > 0 ? ChatFormatting.GREEN : ChatFormatting.WHITE));
        }
        return 1;
    }

    private static int citizen(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        final String name = StringArgumentType.getString(c, "name").trim();
        for (final IColony colony : IColonyManager.getInstance().getAllColonies())
        {
            for (final ICitizenData cd : colony.getCitizenManager().getCitizens())
            {
                if (cd.getName().equalsIgnoreCase(name) || cd.getName().toLowerCase().startsWith(name.toLowerCase()))
                {
                    send(c, Component.literal(cd.getName() + " (colony " + colony.getID() + ")").withStyle(ChatFormatting.GOLD));
                    send(c, Component.literal("Personality: " + rt.personality(cd).describe()));
                    send(c, Component.literal("Work building: " + (cd.getWorkBuilding() == null ? "none"
                        : Component.translatable(cd.getWorkBuilding().getBuildingDisplayName()).getString())));
                    send(c, Component.literal("Knows of " + rt.knowledge().knownNeedCount(colony.getID(), cd.getId()) + " needs, studied "
                        + rt.knowledge().studiedBy(colony.getID(), cd.getId()).size() + " [Can Make] signs"));
                    final int journal = rt.notes().findJournal(cd);
                    send(c, Component.literal("Journal: " + (journal < 0 ? "none (will request a book and quill when it has notes)"
                        : com.kenmunk.smarternpc.notes.Journals.pageCount(cd.getInventory().getStackInSlot(journal)) + " pages")
                        + ", knows " + rt.knowledge().notesOf(colony.getID(), cd.getId()).size() + " notes"));
                    for (final LearnedRecipe r : rt.data().learnedBy(colony.getID(), cd.getId()))
                    {
                        send(c, Component.literal("  learned " + r.recipeName() + " (decision #" + r.decisionId() + ")").withStyle(ChatFormatting.GRAY));
                    }
                    return 1;
                }
            }
        }
        c.getSource().sendFailure(Component.literal("No citizen named " + name));
        return 0;
    }

    private static int feedback(final CommandContext<CommandSourceStack> c, final DecisionService.PlayerVerdict verdict)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        send(c, DecisionService.playerFeedback(rt, c.getSource().getLevel(), LongArgumentType.getLong(c, "id"), verdict));
        return 1;
    }

    private static int scan(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        rt.scanAllNow();
        send(c, Component.literal("Scanned all colonies and boards."));
        return status(c);
    }

    private static int brainInfo(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        send(c, Component.literal(rt.data().brain.describe()));
        return 1;
    }

    private static int brainReset(final CommandContext<CommandSourceStack> c)
    {
        final SmartNpcRuntime rt = rt(c);
        if (rt == null)
        {
            return 0;
        }
        rt.data().brain.resetNetwork();
        rt.data().setDirty();
        send(c, Component.literal("Brain reset to the heuristic prior. " + rt.data().brain.describe()));
        return 1;
    }

    private static void send(final CommandContext<CommandSourceStack> c, final Component msg)
    {
        c.getSource().sendSuccess(() -> msg, false);
    }
}
