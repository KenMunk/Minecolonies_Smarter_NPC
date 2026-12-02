package com.kenmunk.smarternpc.colony;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.util.Tuple;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.HashMap;
import java.util.Map;

/**
 * Item counts by item type (components ignored) for one decision round: the colony's warehouses, plus
 * individual buildings and citizen inventories on demand. Built once per scan, because warehouse scans
 * are not cheap.
 */
public final class Stock
{
    private final Map<Item, Integer> warehouse = new HashMap<>();
    private final Map<BlockPos, Map<Item, Integer>> buildings = new HashMap<>();
    private final Map<Integer, Map<Item, Integer>> citizens = new HashMap<>();

    public Stock(final IColony colony)
    {
        for (final IWareHouse wh : colony.getServerBuildingManager().getWareHouses())
        {
            if (wh.getTileEntity() == null)
            {
                continue;
            }
            for (final Tuple<ItemStack, BlockPos> t : wh.getTileEntity().getMatchingItemStacksInWarehouse(s -> !s.isEmpty()))
            {
                warehouse.merge(t.getA().getItem(), t.getA().getCount(), Integer::sum);
            }
        }
    }

    public int inWarehouse(final Item item)
    {
        return warehouse.getOrDefault(item, 0);
    }

    public int inBuilding(final IBuilding building, final Item item)
    {
        return buildings.computeIfAbsent(building.getPosition(), p -> count(building)).getOrDefault(item, 0);
    }

    public int inCitizen(final ICitizenData citizen, final Item item)
    {
        return citizens.computeIfAbsent(citizen.getId(), id -> count(citizen.getInventory())).getOrDefault(item, 0);
    }

    /** What a citizen can reach without asking anyone: its own inventory, its building, and the warehouse. */
    public int reachable(final ICitizenData citizen, final IBuilding building, final Item item)
    {
        return inWarehouse(item) + inBuilding(building, item) + inCitizen(citizen, item);
    }

    private static Map<Item, Integer> count(final IBuilding building)
    {
        final Map<Item, Integer> m = new HashMap<>();
        try
        {
            for (final IItemHandler h : building.getHandlers())
            {
                addAll(m, h);
            }
        }
        catch (final RuntimeException e)
        {
            // An unloaded or broken container: count what we have.
        }
        return m;
    }

    private static Map<Item, Integer> count(final IItemHandler handler)
    {
        final Map<Item, Integer> m = new HashMap<>();
        addAll(m, handler);
        return m;
    }

    private static void addAll(final Map<Item, Integer> m, final IItemHandler h)
    {
        for (int i = 0; i < h.getSlots(); i++)
        {
            final ItemStack s = h.getStackInSlot(i);
            if (!s.isEmpty())
            {
                m.merge(s.getItem(), s.getCount(), Integer::sum);
            }
        }
    }
}
