package com.kenmunk.smarternpc.notes;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookLayoutTest
{
    @Test
    void glyphWidthsMatchTheVanillaFont()
    {
        assertEquals(4, BookLayout.width(' '));
        assertEquals(2, BookLayout.width('i'));
        assertEquals(3, BookLayout.width('l'));
        assertEquals(6, BookLayout.width('W'));
        assertEquals(7, BookLayout.width('@'));
        assertEquals(9, BookLayout.width('\u00e9'), "non-ASCII is over-estimated so pages never overflow");
    }

    @Test
    void linesNeverExceedThePageWidth()
    {
        final String text = "LEARNED Oak Stairs <- 6 Oak Planks (3x3 crafting) at my Sawmill, 80% of ingredients on hand. Need #12. -Alice, day 4";
        for (final String line : BookLayout.lines(text))
        {
            assertTrue(BookLayout.width(line) <= BookLayout.PAGE_WIDTH_PX, line);
        }
    }

    @Test
    void longWordsAreSplit()
    {
        final List<String> lines = BookLayout.lines("W".repeat(40));
        assertTrue(lines.size() >= 2);
        lines.forEach(l -> assertTrue(BookLayout.width(l) <= BookLayout.PAGE_WIDTH_PX));
    }

    @Test
    void pagesHoldAtMostFourteenLinesAndAreTagged()
    {
        final String body = "word ".repeat(400);
        final List<String> pages = BookLayout.pages("[Note 3]", body, p -> "[Note 3 p" + p + "]");
        assertTrue(pages.size() > 2);
        assertTrue(pages.get(0).startsWith("[Note 3] "));
        for (int i = 0; i < pages.size(); i++)
        {
            final String page = pages.get(i);
            assertTrue(page.split("\n", -1).length <= BookLayout.LINES_PER_PAGE, "page " + i + " has too many lines");
            assertTrue(page.length() <= BookLayout.MAX_PAGE_CHARS);
            assertTrue(BookLayout.fits(page));
            if (i > 0)
            {
                assertTrue(page.startsWith("[Note 3 p" + (i + 1) + "]\n"), page);
            }
        }
    }

    @Test
    void shortNoteIsOnePage()
    {
        assertEquals(1, BookLayout.pages("[Note 1]", "RESULT Oak Stairs: OK. -Alice, day 2", p -> "x").size());
    }
}
