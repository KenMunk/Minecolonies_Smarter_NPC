package com.kenmunk.smarternpc.notes;

import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.component.WrittenBookContent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reading and writing real book items. A note takes one or more pages: the first starts with {@code [Note N]}, later
 * ones with {@code [Note N p2]}, {@code [Note N p3]}, ... Everything else in a book (player scribbles) is ignored.
 * Every page respects the vanilla page limits (see {@link BookLayout}); a note is never split across two books.
 */
public final class Journals
{
    private static final Pattern TAG = Pattern.compile("\\[Note (\\d+)(?: p(\\d+))?]");
    /** A book with fewer free pages than this is retired: the longest note we write fits in this many pages. */
    public static final int ROOM_RESERVE = 4;

    private Journals()
    {
    }

    public static boolean isWritable(final ItemStack stack)
    {
        return stack.is(Items.WRITABLE_BOOK);
    }

    public static boolean isBook(final ItemStack stack)
    {
        return stack.is(Items.WRITABLE_BOOK) || stack.is(Items.WRITTEN_BOOK);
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

    /** A book and quill that can still take any note. */
    public static boolean hasRoom(final ItemStack stack)
    {
        return isWritable(stack) && pageCount(stack) <= WritableBookContent.MAX_PAGES - ROOM_RESERVE;
    }

    public static boolean hasRoomFor(final ItemStack stack, final int pages)
    {
        return isWritable(stack) && pageCount(stack) + pages <= WritableBookContent.MAX_PAGES;
    }

    /** A blank, unnamed book and quill: a spare volume. */
    public static boolean isBlank(final ItemStack stack)
    {
        return isWritable(stack) && pageCount(stack) == 0 && !stack.has(DataComponents.CUSTOM_NAME);
    }

    /** A volume that holds notes but can't take more: it belongs on a library shelf. */
    public static boolean isRetired(final ItemStack stack)
    {
        return isBook(stack) && !hasRoom(stack) && !noteIds(stack).isEmpty();
    }

    /** Note ids found on the book's pages (writable or written), in page order. */
    public static Set<Integer> noteIds(final ItemStack stack)
    {
        return notePages(stack).keySet();
    }

    /** The note pages of a book, grouped by note id, in page order. */
    public static Map<Integer, List<String>> notePages(final ItemStack stack)
    {
        final Map<Integer, List<String>> out = new LinkedHashMap<>();
        for (final String page : pages(stack))
        {
            final Matcher m = TAG.matcher(page);
            if (m.find() && m.start() < 8)
            {
                try
                {
                    out.computeIfAbsent(Integer.parseInt(m.group(1)), k -> new ArrayList<>()).add(page);
                }
                catch (final NumberFormatException ignored)
                {
                    // not one of ours
                }
            }
        }
        return out;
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

    /** Appends one page (cut to the 1024-character limit). @return false if the book is full or not writable */
    public static boolean appendPage(final ItemStack stack, final String text)
    {
        return appendNote(stack, List.of(text));
    }

    /**
     * Appends all pages of one note, or nothing if they don't all fit.
     *
     * @return false if the stack isn't a book and quill or lacks room for every page
     */
    public static boolean appendNote(final ItemStack stack, final List<String> notePages)
    {
        if (!hasRoomFor(stack, notePages.size()))
        {
            return false;
        }
        final List<Filterable<String>> pages = new ArrayList<>(stack.getOrDefault(DataComponents.WRITABLE_BOOK_CONTENT, WritableBookContent.EMPTY).pages());
        for (final String text : notePages)
        {
            pages.add(Filterable.passThrough(text.length() > BookLayout.MAX_PAGE_CHARS ? text.substring(0, BookLayout.MAX_PAGE_CHARS) : text));
        }
        stack.set(DataComponents.WRITABLE_BOOK_CONTENT, new WritableBookContent(pages));
        return true;
    }

    /**
     * Copies whole notes into a book and quill, skipping ids in {@code skip} (and adding the ones copied to it).
     *
     * @return notes copied; stops at the first note that doesn't fit
     */
    public static int copyNotes(final ItemStack target, final Map<Integer, List<String>> notes, final Set<Integer> skip)
    {
        int added = 0;
        for (final Map.Entry<Integer, List<String>> e : notes.entrySet())
        {
            if (skip.contains(e.getKey()))
            {
                continue;
            }
            if (!appendNote(target, e.getValue()))
            {
                break;
            }
            skip.add(e.getKey());
            added++;
        }
        return added;
    }

    /** Names an unnamed book and quill "<owner>'s Journal" (with a volume number after the first). */
    public static void claim(final ItemStack stack, final String owner, final int volume)
    {
        if (!stack.has(DataComponents.CUSTOM_NAME))
        {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(owner + "'s Journal" + (volume > 1 ? ", Vol. " + volume : "")));
        }
    }

    public static void claim(final ItemStack stack, final String owner)
    {
        claim(stack, owner, 1);
    }

    public static boolean isNamed(final ItemStack stack, final String prefix)
    {
        return stack.has(DataComponents.CUSTOM_NAME) && stack.getHoverName().getString().startsWith(prefix);
    }
}
