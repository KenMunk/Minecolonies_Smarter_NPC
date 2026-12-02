package com.kenmunk.smarternpc.notes;

import java.util.ArrayList;
import java.util.List;

/**
 * Lays text out on book-and-quill pages the way the vanilla book screen does, so every page colonists write fits on
 * screen with nothing cut off. Plain Java (no Minecraft types), so it is unit-testable.
 * <p>
 * Limits, from the 1.21.1 client: a page is 114 px wide and 128 px tall with 9 px lines (14 lines), and the book
 * editor accepts at most 1024 characters per page ({@code WritableBookContent.PAGE_EDIT_LENGTH}). Glyph advances are
 * measured from {@code assets/minecraft/textures/font/ascii.png} (glyph width + 1 px spacing; space is 4 px).
 * Characters outside printable ASCII are counted as 9 px, at least as wide as any vanilla fallback glyph, so a
 * page never overflows (it may end a little early).
 */
public final class BookLayout
{
    public static final int PAGE_WIDTH_PX = 114;
    public static final int LINES_PER_PAGE = 14;
    public static final int MAX_PAGE_CHARS = 1024;
    public static final int MAX_PAGES = 100;
    private static final int UNKNOWN_GLYPH_PX = 9;

    /** Advances for ' ' (32) through '~' (126). */
    private static final int[] ASCII_PX = {
        4, 2, 4, 6, 6, 6, 6, 2, 4, 4, 4, 6, 2, 6, 2, 6,
        6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 2, 2, 5, 6, 5, 6,
        7, 6, 6, 6, 6, 6, 6, 6, 6, 4, 6, 6, 6, 6, 6, 6,
        6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 4, 6, 4, 6, 6,
        3, 6, 6, 6, 6, 6, 5, 6, 6, 2, 6, 5, 3, 6, 6, 6,
        6, 6, 6, 6, 4, 6, 6, 6, 6, 6, 6, 4, 2, 4, 7};

    private BookLayout()
    {
    }

    public static int width(final char c)
    {
        return c >= 32 && c <= 126 ? ASCII_PX[c - 32] : UNKNOWN_GLYPH_PX;
    }

    public static int width(final CharSequence s)
    {
        int w = 0;
        for (int i = 0; i < s.length(); i++)
        {
            w += width(s.charAt(i));
        }
        return w;
    }

    /** Word-wraps to lines of at most {@link #PAGE_WIDTH_PX}; words longer than a line are split. */
    public static List<String> lines(final String text)
    {
        final List<String> out = new ArrayList<>();
        for (final String paragraph : text.split("\n", -1))
        {
            StringBuilder cur = new StringBuilder();
            for (final String word : paragraph.trim().split(" +"))
            {
                if (word.isEmpty())
                {
                    continue;
                }
                final String candidate = cur.isEmpty() ? word : cur + " " + word;
                if (width(candidate) <= PAGE_WIDTH_PX)
                {
                    cur = new StringBuilder(candidate);
                    continue;
                }
                if (!cur.isEmpty())
                {
                    out.add(cur.toString());
                }
                cur = new StringBuilder();
                for (final char ch : word.toCharArray())
                {
                    if (width(cur) + width(ch) > PAGE_WIDTH_PX)
                    {
                        out.add(cur.toString());
                        cur = new StringBuilder();
                    }
                    cur.append(ch);
                }
            }
            out.add(cur.toString());
        }
        return out;
    }

    /**
     * Splits a note into pages. The first page starts with {@code firstHeader} (e.g. "[Note 12]"); each later page
     * starts with a line made by {@code continuation} (e.g. "[Note 12 p2]") so every page stays attributable.
     * Lines are joined with explicit newlines at our wrap points, so the client never re-wraps them.
     */
    public static List<String> pages(final String firstHeader, final String body, final java.util.function.IntFunction<String> continuation)
    {
        final List<String> all = lines(firstHeader + " " + body);
        final List<String> pages = new ArrayList<>();
        int i = 0;
        int pageNo = 1;
        while (i < all.size())
        {
            final List<String> page = new ArrayList<>();
            if (pageNo > 1)
            {
                page.add(continuation.apply(pageNo));
            }
            while (i < all.size() && page.size() < LINES_PER_PAGE && length(page, all.get(i)) <= MAX_PAGE_CHARS)
            {
                page.add(all.get(i++));
            }
            pages.add(String.join("\n", page));
            pageNo++;
        }
        return pages;
    }

    /** True if a page's text fits the vanilla page: at most 14 wrapped lines and 1024 characters. */
    public static boolean fits(final String page)
    {
        return page.length() <= MAX_PAGE_CHARS && lines(page).size() <= LINES_PER_PAGE;
    }

    private static int length(final List<String> page, final String next)
    {
        int n = next.length();
        for (final String l : page)
        {
            n += l.length() + 1;
        }
        return n;
    }
}
