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
        modBus.addListener((RegisterGameTestsEvent e) -> {
            e.register(BoardGameTests.class);
            e.register(FeatureGameTests.class);
        });

        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> SmartNpcRuntime.start(e.getServer()));
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStoppingEvent e) -> SmartNpcRuntime.stopping());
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
        NeoForge.EVENT_BUS.addListener(SmarterNpc::onChat);
        NeoForge.EVENT_BUS.addListener(SmarterNpc::onHurt);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.AddReloadListenerEvent e) -> {
            e.addListener(new com.kenmunk.smarternpc.colony.work.RecruitItems.Listener());
            e.addListener(new com.kenmunk.smarternpc.colony.work.RecruitItems.CallingsListener());
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingDeathEvent e) -> {
            final SmartNpcRuntime rt = SmartNpcRuntime.get();
            if (rt != null && !e.getEntity().level().isClientSide())
            {
                try
                {
                    rt.militia().onDeath(e.getEntity(), e.getSource());
                }
                catch (final RuntimeException ex)
                {
                    LOGGER.error("[smarternpc] Militia death bookkeeping failed", ex);
                }
            }
        });
        LOGGER.info("Smarter NPCs loading");
    }

    /** Gives every server-side citizen the board-visit and Feature 2–4 AI states, and travelers theirs. */
    private static void onEntityJoin(final EntityJoinLevelEvent event)
    {
        if (event.getLevel().isClientSide())
        {
            return;
        }
        try
        {
            if (event.getEntity() instanceof EntityCitizen citizen)
            {
                VisitService.register(citizen);
                com.kenmunk.smarternpc.colony.NewStates.register(citizen);
            }
            else if (event.getEntity() instanceof com.minecolonies.core.entity.visitor.VisitorCitizen visitor)
            {
                com.kenmunk.smarternpc.colony.NewStates.register(visitor);
            }
        }
        catch (final RuntimeException e)
        {
            LOGGER.error("[smarternpc] Could not add AI states to a citizen", e);
        }
    }

    /** Right-clicking a colonist-written sign shows its full details in chat (SignShop style). */
    /** A player hurting a protester breaks up the protest (and the colony remembers). */
    private static void onHurt(final net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent event)
    {
        if (!(event.getEntity() instanceof com.minecolonies.core.entity.citizen.EntityCitizen citizen)
            || !(event.getSource().getEntity() instanceof net.minecraft.server.level.ServerPlayer player)
            || !(citizen.level() instanceof net.minecraft.server.level.ServerLevel level) || citizen.getCitizenData() == null)
        {
            return;
        }
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        if (rt != null && rt.protests().protesting(citizen.getCitizenData()))
        {
            rt.grievances().violence(level, citizen.getCitizenData(), player);
        }
    }

    /** "thanks Alice!" in chat thanks Alice (or the nearest colonist when nobody is named). */
    private static void onChat(final net.neoforged.neoforge.event.ServerChatEvent event)
    {
        final net.minecraft.server.level.ServerPlayer player = event.getPlayer();
        final String message = event.getRawText();
        player.getServer().execute(() -> {
            final SmartNpcRuntime rt = SmartNpcRuntime.get();
            if (rt == null || !Config.ENABLED.get() || !(player.level() instanceof net.minecraft.server.level.ServerLevel level))
            {
                return;
            }
            for (final var citizen : com.kenmunk.smarternpc.colony.Thanks.addressees(player, message))
            {
                player.sendSystemMessage(com.kenmunk.smarternpc.colony.Thanks.thank(rt, level, player, citizen));
            }
        });
    }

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
