package com.kenmunk.smarternpc.board;

import com.kenmunk.smarternpc.colony.CitizenChat;
import com.kenmunk.smarternpc.colony.RecipeOptions;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.SignAssignment;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** What a player sees in chat when right-clicking a managed sign (the same details a studying colonist reads). */
public final class SignDetails
{
    private SignDetails()
    {
    }

    public static void show(final SmartNpcRuntime rt, final ServerLevel level, final ServerPlayer player, final SignAssignment a)
    {
        final long now = level.getGameTime();
        if (a.kind() == SignAssignment.Kind.NEED)
        {
            final NeedRecord n = rt.data().needs.get(a.needId());
            if (n == null)
            {
                player.sendSystemMessage(Component.literal("This need is no longer tracked."));
                return;
            }
            player.sendSystemMessage(Component.literal("[Need #" + n.id + "] ").withStyle(ChatFormatting.BLUE, ChatFormatting.BOLD)
                .append(Component.literal(n.count + "x " + n.itemName).withStyle(ChatFormatting.WHITE)));
            player.sendSystemMessage(Component.literal("  for " + n.requesterName + ", open " + (now - n.createdTick) / 1200 + " min, "
                + n.state + (n.isActive() ? (n.atPlayer ? " (waiting on you or a crafter)" : " (the colony is handling it)") : "")));
            if (!n.claimedBy.isEmpty())
            {
                player.sendSystemMessage(Component.literal("  claimed by " + n.claimedBy));
            }
            for (final DecisionRecord d : rt.data().decisions.values())
            {
                if (d.needId == n.id && d.learn)
                {
                    player.sendSystemMessage(Component.literal("  " + d.citizenName + " learned " + d.recipeName)
                        .append(d.closed ? Component.literal(" (closed)").withStyle(ChatFormatting.GRAY)
                            : CitizenChat.feedbackButtons(d.id, !d.undone)));
                }
            }
            return;
        }

        if (a.kind() == SignAssignment.Kind.PETITION)
        {
            final com.kenmunk.smarternpc.data.Grievance g = rt.data().grievances.get(a.needId());
            if (g == null)
            {
                player.sendSystemMessage(Component.literal("This petition is no longer tracked."));
                return;
            }
            player.sendSystemMessage(rt.grievances().describe(IColonyManager.getInstance().getColonyByWorld(a.colonyId(), level), g, level.getGameTime()));
            if (g.active())
            {
                player.sendSystemMessage(com.kenmunk.smarternpc.colony.GrievanceService.buttons(g));
            }
            return;
        }
        if (a.kind() == SignAssignment.Kind.NOTICE)
        {
            final com.kenmunk.smarternpc.data.Citation c = rt.data().citations.get(a.needId());
            if (c == null)
            {
                player.sendSystemMessage(Component.literal("This notice is no longer tracked."));
                return;
            }
            player.sendSystemMessage(com.kenmunk.smarternpc.colony.Enforcement.describe(c, level.getGameTime()));
            if (c.state.open())
            {
                player.sendSystemMessage(com.kenmunk.smarternpc.colony.Enforcement.buttons(c));
            }
            return;
        }
        final IColony colony = IColonyManager.getInstance().getColonyByWorld(a.colonyId(), level);
        if (colony != null && a.kind() == SignAssignment.Kind.HIRING)
        {
            for (final com.kenmunk.smarternpc.colony.career.Hiring.Window w : rt.careers().hiring().windows(colony.getID()))
            {
                if (w.id == a.needId())
                {
                    final StringBuilder sb = new StringBuilder();
                    w.applicants.keySet().forEach(id -> {
                        final com.minecolonies.api.colony.ICitizenData c = colony.getCitizenManager().getCivilian(id);
                        sb.append(c == null ? "#" + id : c.getName()).append(", ");
                    });
                    player.sendSystemMessage(Component.literal("[Hiring] ").withStyle(ChatFormatting.DARK_AQUA, ChatFormatting.BOLD)
                        .append(Component.literal(w.job + " at " + w.hut.toShortString()).withStyle(ChatFormatting.WHITE)));
                    player.sendSystemMessage(Component.literal("  posted " + (now - w.clockStart()) / 20 + "s ago, closes in "
                        + Math.max(0, com.kenmunk.smarternpc.Config.HIRING_WINDOW_TICKS.get() - (now - w.clockStart())) / 20 + "s; "
                        + w.knowers.size() + " know of it; applicants: " + (sb.length() == 0 ? "none yet" : sb.substring(0, sb.length() - 2))));
                    return;
                }
            }
            player.sendSystemMessage(Component.literal("This opening has been filled."));
            return;
        }
        if (colony != null && a.kind() == SignAssignment.Kind.SEEKING)
        {
            final com.minecolonies.api.colony.ICitizenData c = colony.getCitizenManager().getCivilian(a.needId());
            if (c == null)
            {
                player.sendSystemMessage(Component.literal("This colonist is gone."));
                return;
            }
            player.sendSystemMessage(Component.literal("[Seeking] ").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.BOLD)
                .append(Component.literal(c.getName()).withStyle(ChatFormatting.WHITE)));
            for (final Component line : rt.careers().describe(colony, c, false, now))
            {
                player.sendSystemMessage(line);
            }
            player.sendSystemMessage(com.kenmunk.smarternpc.colony.career.CareerService.askButtons(c));
            return;
        }
        if (colony != null && a.kind() == SignAssignment.Kind.CREW)
        {
            final com.kenmunk.smarternpc.data.CrewData.Contract k = rt.data().crews.contracts.get(
                com.kenmunk.smarternpc.data.CrewData.hutKey(colony.getID(), a.building()));
            if (k == null)
            {
                player.sendSystemMessage(Component.literal("This crew has finished."));
                return;
            }
            final com.minecolonies.api.colony.ICitizenData b = colony.getCitizenManager().getCivilian(k.builderId);
            final com.kenmunk.smarternpc.data.CrewData.Purse purse = rt.data().crews.purse(colony.getID(), k.hut);
            player.sendSystemMessage(Component.literal("[Crew] ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                .append(Component.literal((b == null ? "?" : b.getName()) + ", a " + k.orderSize + "-resource job").withStyle(ChatFormatting.WHITE)));
            if (k.state == com.kenmunk.smarternpc.data.CrewData.State.OFFERED)
            {
                player.sendSystemMessage(Component.literal("  offering: " + k.volunteers.size() + " volunteer(s); the builder decides in "
                    + Math.max(0, com.kenmunk.smarternpc.Config.CREW_OFFER_TICKS.get() - (now - k.offerTick)) / 20 + "s"));
            }
            else
            {
                player.sendSystemMessage(Component.literal("  " + k.state.name().toLowerCase() + ": " + k.helpers.size() + " hands, " + k.wagePerDay()
                    + " " + k.wageItem + "/day; purse " + purse.count + " " + purse.item + "; days " + k.daysWorked + ", ticks saved "
                    + (int) k.ticksSaved));
            }
            player.sendSystemMessage(com.kenmunk.smarternpc.colony.career.CareerService.button("Call off", ChatFormatting.GOLD,
                "/smartnpc crew calloff " + k.colonyId + " " + k.hut.getX() + " " + k.hut.getY() + " " + k.hut.getZ(),
                "Cancel the wage request and send the crew home. The purse is never returned."));
            return;
        }
        final IBuilding building = colony == null ? null : colony.getServerBuildingManager().getBuilding(a.building());
        if (building == null)
        {
            player.sendSystemMessage(Component.literal("That building no longer exists."));
            return;
        }
        player.sendSystemMessage(Component.literal("[Can Make] ").withStyle(ChatFormatting.DARK_GREEN, ChatFormatting.BOLD)
            .append(Component.translatable(building.getBuildingDisplayName()).withStyle(ChatFormatting.WHITE)));
        for (final ICraftingBuildingModule m : RecipeOptions.craftingModules(building))
        {
            final RecipeOptions.Capacity cap = RecipeOptions.capacity(m, colony);
            final List<String> names = RecipeOptions.recipeNames(m);
            player.sendSystemMessage(Component.literal("  " + m.getCustomRecipeKey() + ": " + cap.used() + "/" + cap.max() + " recipes"
                + (cap.full() ? " (FULL)" : "")).withStyle(ChatFormatting.GRAY));
            player.sendSystemMessage(Component.literal("    " + (names.isEmpty() ? "(none)" : String.join(", ", names))));
        }
    }
}
