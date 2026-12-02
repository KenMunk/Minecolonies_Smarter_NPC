package com.kenmunk.smarternpc.board;

import java.util.ArrayList;
import java.util.List;

/** Plain-text fitting for sign lines (no Minecraft types, so it is unit-testable). */
public final class TextLayout
{
    private TextLayout()
    {
    }

    /** Truncates with a trailing '.' when too long. */
    public static String fit(final String s, final int max)
    {
        if (max <= 1)
        {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + ".";
    }

    /** Word-wraps into exactly {@code lines} lines (padding with empty ones), truncating the last. */
    public static List<String> wrap(final String text, final int width, final int lines)
    {
        final List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        final String[] words = text.trim().split("\\s+");
        for (int i = 0; i < words.length; i++)
        {
            final String w = words[i];
            if (cur.isEmpty())
            {
                cur.append(w);
            }
            else if (cur.length() + 1 + w.length() <= width)
            {
                cur.append(' ').append(w);
            }
            else
            {
                out.add(cur.toString());
                cur = new StringBuilder(w);
                if (out.size() == lines - 1)
                {
                    // last line: take everything left; fit() truncates it
                    for (int j = i + 1; j < words.length; j++)
                    {
                        cur.append(' ').append(words[j]);
                    }
                    break;
                }
            }
        }
        if (!cur.isEmpty())
        {
            out.add(cur.toString());
        }
        while (out.size() < lines)
        {
            out.add("");
        }
        while (out.size() > lines)
        {
            out.remove(out.size() - 1);
        }
        out.replaceAll(line -> fit(line, width));
        return out;
    }
}
