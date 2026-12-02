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
