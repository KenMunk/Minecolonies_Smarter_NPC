package com.kenmunk.smarternpc;

import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.board.SignDetails;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.colony.VisitService;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

@Mod(SmarterNpc.MOD_ID)
public final class SmarterNpc
{
    public static final String MOD_ID = "smarternpc";
    public static final Logger LOGGER = LogUtils.getLogger();

    public SmarterNpc(final IEventBus modBus, final ModContainer container)
    {
        container.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
        modBus.addListener((RegisterGameTestsEvent e) -> e.register(BoardGameTests.class));

        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> SmartNpcRuntime.start(e.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> SmartNpcRuntime.stop());
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> {
            final SmartNpcRuntime rt = SmartNpcRuntime.get();
            if (rt != null)
            {
                rt.tick();
            }
        });
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> SmartNpcCommands.register(e.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(SmarterNpc::onEntityJoin);
        NeoForge.EVENT_BUS.addListener(SmarterNpc::onRightClickBlock);
        LOGGER.info("Smarter NPCs loading");
    }

    /** Gives every server-side citizen the "walk to the Need Board" AI state. */
    private static void onEntityJoin(final EntityJoinLevelEvent event)
    {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof EntityCitizen citizen))
        {
            return;
        }
        try
        {
            VisitService.register(citizen);
        }
        catch (final RuntimeException e)
        {
            LOGGER.error("[smarternpc] Could not add board-visit AI to a citizen", e);
        }
    }

    /** Right-clicking a colonist-written sign shows its full details in chat (SignShop style). */
    private static void onRightClickBlock(final PlayerInteractEvent.RightClickBlock event)
    {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getEntity() instanceof ServerPlayer player))
        {
            return;
        }
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        if (rt == null)
        {
            return;
        }
        BoardService.assignmentAt(rt.data(), BoardService.dim(level), event.getPos()).ifPresent(a -> {
            SignDetails.show(rt, level, player, a);
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
        });
    }
}
