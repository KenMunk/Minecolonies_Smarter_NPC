package com.kenmunk.smarternpc.board;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.RequestTag;
import com.minecolonies.api.util.InventoryUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.HangingSignItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SignItem;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import net.neoforged.neoforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Colonists put up their own signs: a colonist posting to a board with no free slot places a new sign there, from a sign
 * item in its inventory or its hut (work building, or home when jobless). It requests one through MineColonies' request
 * system when it has none. Placed signs become ordinary board slots. Capped per board by {@code maxBoardSigns}.
 */
public final class SignPlacer
{
    private static final long REQUEST_COOLDOWN = 6000;
    private static final Map<String, Long> lastRequest = new HashMap<>();

    private SignPlacer()
    {
    }

    private static boolean isPlaceableSign(final ItemStack s)
    {
        return !s.isEmpty() && s.getItem() instanceof SignItem && !(s.getItem() instanceof HangingSignItem);
    }

    /** @return the new sign's position, or null (no sign item yet, no room, or the board is at its cap) */
    @Nullable
    public static BlockPos place(final ServerLevel level, final BoardRecord board, final ICitizenData poster, final SmartNpcData data)
    {
        if (!Config.NPC_SIGNS.get() || board.slots.size() + 1 >= Config.MAX_BOARD_SIGNS.get())
        {
            return null;
        }
        // putting up a sign takes being there
        if (poster.getEntity().isEmpty() || poster.getEntity().get().blockPosition().distSqr(board.anchor) > 10 * 10)
        {
            return null;
        }
        if (findSpot(level, board) == null)
        {
            return null;
        }
        final ItemStack sign = takeSign(poster);
        if (sign.isEmpty())
        {
            requestSign(poster, level.getGameTime());
            return null;
        }
        final BlockPos spot = placeAt(level, board, sign, data);
        if (spot == null)
        {
            InventoryUtils.addItemStackToItemHandler(poster.getInventory(), sign);
            return null;
        }
        SmarterNpc.LOGGER.info("[smarternpc] {} put up a new sign at the board {}", poster.getName(), board.anchor.toShortString());
        return spot;
    }

    /** Puts {@code sign} up at the board's nearest free spot, facing like the anchor. @return where, or null if there's no room */
    @Nullable
    public static BlockPos placeAt(final ServerLevel level, final BoardRecord board, final ItemStack sign, final SmartNpcData data)
    {
        if (!isPlaceableSign(sign))
        {
            return null;
        }
        final BlockPos spot = findSpot(level, board);
        if (spot == null)
        {
            return null;
        }
        final BlockState state = ((SignItem) sign.getItem()).getBlock().defaultBlockState();
        final BlockState placed = state.hasProperty(StandingSignBlock.ROTATION)
            ? state.setValue(StandingSignBlock.ROTATION, rotationLike(level, board.anchor)) : state;
        if (!level.setBlock(spot, placed, 3))
        {
            return null;
        }
        board.slots.add(spot);
        data.setDirty();
        return spot;
    }

    /** Free spots within the slot radius: replaceable air on a sturdy block, near the anchor's height, closest first. */
    @Nullable
    private static BlockPos findSpot(final ServerLevel level, final BoardRecord board)
    {
        final int r = Config.BOARD_SLOT_RADIUS.get();
        final List<BlockPos> spots = new ArrayList<>();
        for (final BlockPos p : BlockPos.betweenClosed(board.anchor.offset(-r, -1, -r), board.anchor.offset(r, 1, r)))
        {
            if (p.equals(board.anchor) || !level.isLoaded(p))
            {
                continue;
            }
            final BlockState here = level.getBlockState(p);
            final BlockPos below = p.below();
            if (here.isAir() && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP) && level.getBlockEntity(p) == null
                && level.getBlockState(p.above()).isAir())
            {
                spots.add(p.immutable());
            }
        }
        spots.sort(Comparator.comparingDouble((BlockPos p) -> p.distSqr(board.anchor)).thenComparingInt(p -> Math.abs(p.getY() - board.anchor.getY())));
        return spots.isEmpty() ? null : spots.get(0);
    }

    /** Face the same way as the anchor, so the board reads as one. */
    private static int rotationLike(final ServerLevel level, final BlockPos anchor)
    {
        final BlockState a = level.getBlockState(anchor);
        if (a.hasProperty(StandingSignBlock.ROTATION))
        {
            return a.getValue(StandingSignBlock.ROTATION);
        }
        if (a.hasProperty(WallSignBlock.FACING))
        {
            return RotationSegment.convertToSegment(a.getValue(WallSignBlock.FACING));
        }
        return 0;
    }

    @Nullable
    private static IBuilding hutOf(final ICitizenData c)
    {
        return c.getWorkBuilding() != null ? c.getWorkBuilding() : c.getHomeBuilding();
    }

    /** One sign from the colonist's inventory, or else from its hut (where requested signs are delivered). */
    private static ItemStack takeSign(final ICitizenData c)
    {
        final ItemStack own = takeFrom(c.getInventory());
        if (!own.isEmpty())
        {
            return own;
        }
        final IBuilding hut = hutOf(c);
        if (hut != null)
        {
            for (final IItemHandler h : hut.getHandlers())
            {
                final ItemStack s = takeFrom(h);
                if (!s.isEmpty())
                {
                    return s;
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack takeFrom(final IItemHandler h)
    {
        for (int slot = 0; slot < h.getSlots(); slot++)
        {
            if (isPlaceableSign(h.getStackInSlot(slot)))
            {
                return h.extractItem(slot, 1, false);
            }
        }
        return ItemStack.EMPTY;
    }

    /** Asks for a sign (any wood) through the request system: warehouse, then crafters, then the player. */
    private static void requestSign(final ICitizenData c, final long now)
    {
        final IBuilding hut = hutOf(c);
        if (hut == null)
        {
            return;
        }
        final String key = SmartNpcData.citizenKey(c.getColony().getID(), c.getId());
        if (now - lastRequest.getOrDefault(key, Long.MIN_VALUE / 2) < REQUEST_COOLDOWN)
        {
            return;
        }
        for (final IRequest<?> r : hut.getOpenRequests(c.getId()))
        {
            if (r.getRequest() instanceof RequestTag t && t.getTag().equals(ItemTags.SIGNS))
            {
                return; // already asked
            }
        }
        lastRequest.put(key, now);
        try
        {
            hut.createRequest(c, new RequestTag(ItemTags.SIGNS, 1), true);
            SmarterNpc.LOGGER.info("[smarternpc] {} requested a sign to put up at the board", c.getName());
        }
        catch (final RuntimeException e)
        {
            SmarterNpc.LOGGER.warn("[smarternpc] Could not request a sign for {}", c.getName(), e);
        }
    }
}
