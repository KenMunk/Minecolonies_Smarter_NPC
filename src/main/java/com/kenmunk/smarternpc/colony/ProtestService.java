package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.data.Grievance;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.entity.ai.statemachine.states.CitizenAIState;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.inventory.InventoryCitizen;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.minecolonies.core.entity.pathfinding.navigation.EntityNavigationUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import com.minecolonies.api.util.Tuple;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * A protest: colonists who share an unmet need pick up torches and signs (from their hut or the warehouse, or
 * improvised if there are none), gather around a colony member, and chant their demand. It is peaceful: they keep
 * their distance, follow only within the colony, and go home when the need is met, the player promises or tells them
 * to disperse, or the protest runs its course. While they protest, they don't work.
 */
public final class ProtestService
{
    /** The extra AI state. */
    public enum ProtestState implements IState
    {
        PROTEST
    }

    private static final String IMPROVISED = "smarternpc_protest";
    private static final int CHANT_EVERY = 200;

    private static final class Protest
    {
        final int grievanceId;
        final int colonyId;
        final UUID player;
        final long start;
        final Set<Integer> members = new LinkedHashSet<>();
        final Map<Integer, int[]> heldBefore = new HashMap<>();
        long lastChant;

        Protest(final int grievanceId, final int colonyId, final UUID player, final long start)
        {
            this.grievanceId = grievanceId;
            this.colonyId = colonyId;
            this.player = player;
            this.start = start;
        }
    }

    private final SmartNpcRuntime rt;
    private final Map<Integer, Protest> protests = new HashMap<>();
    /** citizenKey -> grievance id */
    private final Map<String, Integer> byCitizen = new HashMap<>();

    ProtestService(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    // ---- AI ----

    /** True while the citizen belongs to a protest (checked by its AI transitions). */
    public boolean protesting(final ICitizenData cd)
    {
        return byCitizen.containsKey(key(cd));
    }

    public IState tick(final EntityCitizen citizen)
    {
        final ICitizenData cd = citizen.getCitizenData();
        if (cd == null || !(citizen.level() instanceof ServerLevel level))
        {
            return CitizenAIState.IDLE;
        }
        final Integer gid = byCitizen.get(key(cd));
        final Protest p = gid == null ? null : protests.get(gid);
        if (p == null)
        {
            byCitizen.remove(key(cd));
            return CitizenAIState.IDLE;
        }
        final ServerPlayer target = level.getServer().getPlayerList().getPlayer(p.player);
        if (target == null || target.level() != level || !cd.getColony().isCoordInColony(level, target.blockPosition()))
        {
            return ProtestState.PROTEST; // wait where they are; the service ends the protest if the player stays away
        }
        if (citizen.distanceToSqr(target) > 16)
        {
            EntityNavigationUtils.walkToPos(citizen, target.blockPosition(), 3, false);
        }
        else
        {
            citizen.getNavigation().stop();
        }
        citizen.getLookControl().setLookAt(target, 30, 30);
        if (citizen.getRandom().nextInt(40) == 0)
        {
            citizen.swing(InteractionHand.MAIN_HAND);
        }
        return ProtestState.PROTEST;
    }

    // ---- lifecycle ----

    /**
     * Starts a protest about {@code g}, aimed at the nearest colony member who is in the colony right now.
     *
     * @return false if no such player is around (the protest waits for another council)
     */
    public boolean start(final IColony colony, final ServerLevel level, final Grievance g, final List<ICitizenData> members)
    {
        final ServerPlayer target = targetPlayer(colony, level);
        if (target == null)
        {
            return false;
        }
        final Protest p = new Protest(g.id, colony.getID(), target.getUUID(), level.getGameTime());
        for (final ICitizenData cd : members)
        {
            if (byCitizen.containsKey(key(cd)))
            {
                continue; // already in another protest
            }
            final InventoryCitizen inv = cd.getInventory();
            p.heldBefore.put(cd.getId(), new int[] {inv.getHeldItemSlot(InteractionHand.MAIN_HAND), inv.getHeldItemSlot(InteractionHand.OFF_HAND)});
            final int torch = obtain(level, colony, cd, s -> s.is(Items.TORCH), Items.TORCH.getDefaultInstance());
            final int sign = obtain(level, colony, cd, s -> s.is(ItemTags.SIGNS), Items.OAK_SIGN.getDefaultInstance());
            if (torch >= 0)
            {
                inv.setHeldItem(InteractionHand.MAIN_HAND, torch);
            }
            if (sign >= 0)
            {
                inv.setHeldItem(InteractionHand.OFF_HAND, sign);
            }
            p.members.add(cd.getId());
            byCitizen.put(key(cd), g.id);
        }
        if (p.members.isEmpty())
        {
            return false;
        }
        protests.put(g.id, p);
        target.sendSystemMessage(Component.translatable("smarternpc.protest.start", p.members.size(), g.itemName)
            .withStyle(net.minecraft.ChatFormatting.RED).append(GrievanceService.buttons(g)));
        SmarterNpc.LOGGER.info("[smarternpc] Protest over grievance #{} ({}): {} colonists gather around {}", g.id, g.itemName,
            p.members.size(), target.getName().getString());
        return true;
    }

    /** Runs every few seconds: chants, and the end of protests whose time is up or whose player left. */
    public void update(final IColony colony, final ServerLevel level)
    {
        final long now = level.getGameTime();
        for (final Protest p : List.copyOf(protests.values()))
        {
            if (p.colonyId != colony.getID())
            {
                continue;
            }
            final Grievance g = rt.data().grievances.get(p.grievanceId);
            if (g == null || !g.active())
            {
                end(level, p.grievanceId, "met");
                continue;
            }
            final ServerPlayer target = level.getServer().getPlayerList().getPlayer(p.player);
            final boolean present = target != null && target.level() == level && colony.isCoordInColony(level, target.blockPosition());
            if (now - p.start > Config.PROTEST_DURATION_TICKS.get() || (!present && now - p.start > 1200))
            {
                rt.grievances().protestEnded(colony, level, g, present ? "timeout" : "absent");
                continue;
            }
            if (present && now - p.lastChant >= CHANT_EVERY)
            {
                p.lastChant = now;
                final List<Integer> ids = new ArrayList<>(p.members);
                final ICitizenData speaker = colony.getCitizenManager().getCivilian(ids.get(level.getRandom().nextInt(ids.size())));
                if (speaker != null)
                {
                    CitizenChat.say(level, speaker, CitizenChat.line(rt.personality(speaker), "chant", g.itemName));
                }
            }
        }
    }

    /** Sends everyone home: restores what they held and puts improvised torches and signs away. */
    public void end(final ServerLevel level, final int grievanceId, final String reason)
    {
        final Protest p = protests.remove(grievanceId);
        if (p == null)
        {
            return;
        }
        final IColony colony = IColonyManager.getInstance().getColonyByWorld(p.colonyId, level);
        for (final int id : p.members)
        {
            byCitizen.remove(p.colonyId + ":" + id);
            final ICitizenData cd = colony == null ? null : colony.getCitizenManager().getCivilian(id);
            if (cd == null)
            {
                continue;
            }
            final InventoryCitizen inv = cd.getInventory();
            for (int i = 0; i < inv.getSlots(); i++)
            {
                final CustomData tag = inv.getStackInSlot(i).get(DataComponents.CUSTOM_DATA);
                if (tag != null && tag.contains(IMPROVISED))
                {
                    inv.setStackInSlot(i, ItemStack.EMPTY);
                }
            }
            final int[] before = p.heldBefore.get(id);
            if (before != null)
            {
                inv.setHeldItem(InteractionHand.MAIN_HAND, before[0]);
                inv.setHeldItem(InteractionHand.OFF_HAND, before[1]);
            }
        }
        SmarterNpc.LOGGER.info("[smarternpc] Protest over grievance #{} ended: {}", grievanceId, reason);
    }

    public boolean isProtest(final int grievanceId)
    {
        return protests.containsKey(grievanceId);
    }

    /** The grievance a protesting citizen marches for, or -1. */
    public int grievanceOf(final ICitizenData cd)
    {
        return byCitizen.getOrDefault(key(cd), -1);
    }

    public List<Integer> members(final int grievanceId)
    {
        final Protest p = protests.get(grievanceId);
        return p == null ? List.of() : List.copyOf(p.members);
    }

    // ---- torches and signs ----

    /** A slot holding a matching item: the citizen's own, then from its hut, then the warehouse, else improvised. */
    private static int obtain(final ServerLevel level, final IColony colony, final ICitizenData cd, final Predicate<ItemStack> wanted,
        final ItemStack improvise)
    {
        final InventoryCitizen inv = cd.getInventory();
        int slot = find(inv, wanted);
        if (slot >= 0)
        {
            return slot;
        }
        final List<IItemHandler> sources = new ArrayList<>();
        final IBuilding hut = cd.getWorkBuilding();
        if (hut != null)
        {
            sources.addAll(hut.getHandlers());
        }
        for (final IWareHouse wh : colony.getServerBuildingManager().getWareHouses())
        {
            if (wh.getTileEntity() == null)
            {
                continue;
            }
            for (final Tuple<ItemStack, BlockPos> t : wh.getTileEntity().getMatchingItemStacksInWarehouse(wanted))
            {
                final IItemHandler h = level.getCapability(Capabilities.ItemHandler.BLOCK, t.getB(), null);
                if (h != null)
                {
                    sources.add(h);
                }
            }
        }
        for (final IItemHandler h : sources)
        {
            for (int i = 0; i < h.getSlots(); i++)
            {
                if (wanted.test(h.getStackInSlot(i)))
                {
                    final ItemStack taken = h.extractItem(i, 1, false);
                    final ItemStack left = ItemHandlerHelper.insertItemStacked(inv, taken, false);
                    if (!left.isEmpty())
                    {
                        h.insertItem(i, left, false);
                        return -1;
                    }
                    return find(inv, wanted);
                }
            }
        }
        final ItemStack made = improvise.copy();
        final CompoundTag tag = new CompoundTag();
        tag.putBoolean(IMPROVISED, true);
        made.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        if (!ItemHandlerHelper.insertItemStacked(inv, made, false).isEmpty())
        {
            return -1;
        }
        return find(inv, s -> wanted.test(s) && s.has(DataComponents.CUSTOM_DATA));
    }

    private static int find(final InventoryCitizen inv, final Predicate<ItemStack> wanted)
    {
        for (int i = 0; i < inv.getSlots(); i++)
        {
            if (wanted.test(inv.getStackInSlot(i)))
            {
                return i;
            }
        }
        return -1;
    }

    @Nullable
    static ServerPlayer targetPlayer(final IColony colony, final ServerLevel level)
    {
        ServerPlayer best = null;
        double bestD = Double.MAX_VALUE;
        for (final ServerPlayer p : level.players())
        {
            if (!p.isSpectator() && colony.getPermissions().isColonyMember(p) && colony.isCoordInColony(level, p.blockPosition()))
            {
                final double d = p.blockPosition().distSqr(colony.getCenter());
                if (d < bestD)
                {
                    bestD = d;
                    best = p;
                }
            }
        }
        return best;
    }

    private static String key(final ICitizenData cd)
    {
        return cd.getColony().getID() + ":" + cd.getId();
    }

    public void clear()
    {
        protests.clear();
        byCitizen.clear();
    }
}
