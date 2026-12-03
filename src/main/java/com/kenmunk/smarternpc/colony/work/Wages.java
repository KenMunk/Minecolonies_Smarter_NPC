package com.kenmunk.smarternpc.colony.work;

import com.kenmunk.smarternpc.SmarterNpc;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.requestable.Stack;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.colony.requestsystem.token.StandardToken;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Payments in items, through the request system (Features 3–4). A building requests the items; when they arrive they
 * are taken out of the hut (and its worker's inventory) and out of the game: every payment is an item sink, like
 * MineColonies' recruit fee.
 */
public final class Wages
{
    public static final Set<RequestState> DELIVERED = EnumSet.of(RequestState.RESOLVED, RequestState.FOLLOWUP_IN_PROGRESS, RequestState.COMPLETED,
        RequestState.RECEIVED, RequestState.FINALIZING, RequestState.OVERRULED);
    public static final Set<RequestState> REFUSED = EnumSet.of(RequestState.CANCELLED, RequestState.FAILED);

    private Wages()
    {
    }

    /** Files a request for {@code count} of {@code item} on behalf of {@code requester}. @return the request id, or null */
    @Nullable
    public static UUID request(final IBuilding building, final ICitizenData requester, final Item item, final int count)
    {
        try
        {
            final IToken<?> token = building.createRequest(requester, new Stack(new ItemStack(item, 1), count, count), false);
            return token != null && token.getIdentifier() instanceof UUID id ? id : null;
        }
        catch (final RuntimeException e)
        {
            SmarterNpc.LOGGER.error("[smarternpc] Could not file a payment request", e);
            return null;
        }
    }

    /** @return the request's state, or null if the request is gone */
    @Nullable
    public static RequestState state(final IColony colony, final UUID id)
    {
        final IRequestManager rm = colony.getRequestManager();
        if (rm == null || id == null)
        {
            return null;
        }
        try
        {
            final IRequest<?> r = rm.getRequestForToken(new StandardToken(id));
            return r == null ? null : r.getState();
        }
        catch (final RuntimeException e)
        {
            return null;
        }
    }

    public static void cancel(final IColony colony, final UUID id)
    {
        final IRequestManager rm = colony.getRequestManager();
        if (rm == null || id == null)
        {
            return;
        }
        try
        {
            rm.updateRequestState(new StandardToken(id), RequestState.CANCELLED);
        }
        catch (final RuntimeException ignored)
        {
            // already gone
        }
    }

    /**
     * Takes up to {@code max} of {@code item} out of the hut and the worker's own inventory (a delivered request may sit in
     * either), destroying them. Marks the request as accepted so the worker AI doesn't go looking for it.
     *
     * @return how many were taken
     */
    public static int collect(final IBuilding building, @Nullable final ICitizenData worker, final Item item, final int max, @Nullable final UUID request)
    {
        int taken = 0;
        for (final IItemHandler h : building.getHandlers())
        {
            taken += take(h, item, max - taken);
            if (taken >= max)
            {
                break;
            }
        }
        if (taken < max && worker != null)
        {
            taken += take(worker.getInventory(), item, max - taken);
        }
        if (worker != null && request != null)
        {
            try
            {
                building.markRequestAsAccepted(worker, new StandardToken(request));
            }
            catch (final RuntimeException ignored)
            {
                // not one of the worker's completed requests
            }
        }
        return taken;
    }

    private static int take(final IItemHandler h, final Item item, final int want)
    {
        int taken = 0;
        for (int slot = 0; slot < h.getSlots() && taken < want; slot++)
        {
            final ItemStack s = h.getStackInSlot(slot);
            if (!s.isEmpty() && s.getItem() == item)
            {
                taken += h.extractItem(slot, Math.min(want - taken, s.getCount()), false).getCount();
            }
        }
        return taken;
    }
}
