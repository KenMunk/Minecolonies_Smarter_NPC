package com.kenmunk.smarternpc.notes;

import com.kenmunk.smarternpc.data.BoardRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The colony library at a Need Board: the current colony journal on the lectern, plus full volumes (colony journal
 * volumes and retired personal journals) kept in chiseled bookshelves within the board radius.
 */
public final class Library
{
    private Library()
    {
    }

    /** Every book in the library: the lectern's first, then the shelves'. */
    public static List<ItemStack> books(final ServerLevel level, final BoardRecord board)
    {
        final List<ItemStack> out = new ArrayList<>();
        final LecternBlockEntity lectern = lectern(level, board);
        if (lectern != null && lectern.hasBook())
        {
            out.add(lectern.getBook());
        }
        for (final ChiseledBookShelfBlockEntity shelf : shelves(level, board))
        {
            for (int i = 0; i < shelf.getContainerSize(); i++)
            {
                final ItemStack s = shelf.getItem(i);
                if (Journals.isBook(s))
                {
                    out.add(s);
                }
            }
        }
        return out;
    }

    public static Set<Integer> noteIds(final ServerLevel level, final BoardRecord board)
    {
        final Set<Integer> ids = new HashSet<>();
        for (final ItemStack b : books(level, board))
        {
            ids.addAll(Journals.noteIds(b));
        }
        return ids;
    }

    /** Puts a book in the first free shelf slot. @return false if every shelf is full (or there are none) */
    public static boolean shelve(final ServerLevel level, final BoardRecord board, final ItemStack book)
    {
        for (final ChiseledBookShelfBlockEntity shelf : shelves(level, board))
        {
            for (int i = 0; i < shelf.getContainerSize(); i++)
            {
                if (shelf.getItem(i).isEmpty() && shelf.canPlaceItem(i, book))
                {
                    shelf.setItem(i, book.copyWithCount(1));
                    return true;
                }
            }
        }
        return false;
    }

    public static int freeShelfSlots(final ServerLevel level, final BoardRecord board)
    {
        int free = 0;
        for (final ChiseledBookShelfBlockEntity shelf : shelves(level, board))
        {
            for (int i = 0; i < shelf.getContainerSize(); i++)
            {
                if (shelf.getItem(i).isEmpty())
                {
                    free++;
                }
            }
        }
        return free;
    }

    /** Puts a book on the lectern, replacing (and returning) the one there. */
    public static ItemStack placeOnLectern(final ServerLevel level, final LecternBlockEntity lectern, final ItemStack book)
    {
        if (lectern.hasBook())
        {
            final ItemStack old = lectern.getBook().copy();
            lectern.setBook(book);
            lectern.setChanged();
            return old;
        }
        LecternBlock.tryPlaceBook(null, level, lectern.getBlockPos(), lectern.getBlockState(), book);
        return ItemStack.EMPTY;
    }

    @javax.annotation.Nullable
    public static LecternBlockEntity lectern(final ServerLevel level, final BoardRecord board)
    {
        return board.lecternPos != null && level.isLoaded(board.lecternPos)
            && level.getBlockEntity(board.lecternPos) instanceof LecternBlockEntity l ? l : null;
    }

    public static List<ChiseledBookShelfBlockEntity> shelves(final ServerLevel level, final BoardRecord board)
    {
        final List<ChiseledBookShelfBlockEntity> out = new ArrayList<>();
        for (final BlockPos p : board.shelves)
        {
            if (level.isLoaded(p) && level.getBlockEntity(p) instanceof ChiseledBookShelfBlockEntity s)
            {
                out.add(s);
            }
        }
        return out;
    }
}
