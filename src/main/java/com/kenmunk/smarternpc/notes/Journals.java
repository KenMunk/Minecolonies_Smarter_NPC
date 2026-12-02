package com.kenmunk.smarternpc.notes;

import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.block.entity.LecternBlockEntity;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reading and writing real book items. A note is a page starting with {@code [Note N]}; everything else on a
 * page (player scribbles, torn-out pages) is ignored.
 */
public final class Journals
{
    private static final Pattern TAG = Pattern.compile("\\[Note (\\d+)]");

    private Journals()
    {
    }

    public static boolean isWritable(final ItemStack stack)
    {
        return stack.is(Items.WRITABLE_BOOK);
    }

    public static int pageCount(final ItemStack stack)
    {
        if (stack.is(Items.WRITABLE_BOOK))
        {
            return stack.getOrDefault(DataComponents.WRITABLE_BOOK_CONTENT, WritableBookContent.EMPTY).pages().size();
        }
        final WrittenBookContent written = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
        return written == null ? 0 : written.pages().size();
    }

    public static boolean hasRoom(final ItemStack stack)
    {
        return isWritable(stack) && pageCount(stack) < WritableBookContent.MAX_PAGES;
    }

    /** Note ids found on the book's pages (writable or written), in page order. */
    public static Set<Integer> noteIds(final ItemStack stack)
    {
        final Set<Integer> ids = new LinkedHashSet<>();
        for (final String page : pages(stack))
        {
            final Matcher m = TAG.matcher(page);
            if (m.find() && m.start() < 8)
            {
                try
                {
                    ids.add(Integer.parseInt(m.group(1)));
                }
                catch (final NumberFormatException ignored)
                {
                    // not one of ours
                }
            }
        }
        return ids;
    }

    public static List<String> pages(final ItemStack stack)
    {
        final List<String> out = new ArrayList<>();
        if (stack.is(Items.WRITABLE_BOOK))
        {
            for (final Filterable<String> p : stack.getOrDefault(DataComponents.WRITABLE_BOOK_CONTENT, WritableBookContent.EMPTY).pages())
            {
                out.add(p.raw());
            }
        }
        else if (stack.is(Items.WRITTEN_BOOK))
        {
            final WrittenBookContent w = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
            if (w != null)
            {
                for (final Filterable<Component> p : w.pages())
                {
                    out.add(p.raw().getString());
                }
            }
        }
        return out;
    }

    /**
     * Appends a page to a book and quill.
     *
     * @return false if the stack isn't a book and quill or is full
     */
    public static boolean appendPage(final ItemStack stack, final String text)
    {
        if (!hasRoom(stack))
        {
            return false;
        }
        final String page = text.length() > WritableBookContent.PAGE_EDIT_LENGTH ? text.substring(0, WritableBookContent.PAGE_EDIT_LENGTH) : text;
        final List<Filterable<String>> pages = new ArrayList<>(stack.getOrDefault(DataComponents.WRITABLE_BOOK_CONTENT, WritableBookContent.EMPTY).pages());
        pages.add(Filterable.passThrough(page));
        stack.set(DataComponents.WRITABLE_BOOK_CONTENT, new WritableBookContent(pages));
        return true;
    }

    /** Names an unnamed book and quill "<owner>'s Journal" so players can tell whose it is. */
    public static void claim(final ItemStack stack, final String owner)
    {
        if (!stack.has(DataComponents.CUSTOM_NAME))
        {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(owner + "'s Journal"));
        }
    }

    /**
     * Copies the given note pages into the lectern's book and quill, skipping notes already in it.
     *
     * @return how many pages were added (0 if the lectern has no book and quill)
     */
    public static int copyToLectern(final LecternBlockEntity lectern, final List<String> notePages)
    {
        final ItemStack book = lectern.getBook().copy();
        if (!isWritable(book))
        {
            return 0;
        }
        final Set<Integer> already = noteIds(book);
        int added = 0;
        for (final String page : notePages)
        {
            final Matcher m = TAG.matcher(page);
            if (m.find() && already.contains(Integer.parseInt(m.group(1))))
            {
                continue;
            }
            if (!appendPage(book, page))
            {
                break;
            }
            added++;
        }
        if (added > 0)
        {
            if (!book.has(DataComponents.CUSTOM_NAME))
            {
                book.set(DataComponents.CUSTOM_NAME, Component.literal("Colony Journal"));
            }
            lectern.setBook(book);
        }
        return added;
    }
}
