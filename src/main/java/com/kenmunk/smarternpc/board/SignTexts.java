package com.kenmunk.smarternpc.board;

import com.kenmunk.smarternpc.data.NeedRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.SignText;

import java.util.List;

/**
 * SignShop-style sign layouts: a bracketed keyword on line 1, details below.
 * Signs fit roughly 15 characters per line, so text is word-wrapped and truncated here.
 */
public final class SignTexts
{
    public static final String ANCHOR = "[Need Board]";
    public static final int LINE_CHARS = 15;
    /** A need older than this is urgent: red keyword, glowing text. */
    public static final long URGENT_AFTER_TICKS = 24000;

    private SignTexts()
    {
    }

    public static SignText anchor()
    {
        return lines(DyeColor.BLACK, false,
            Component.literal(ANCHOR).withStyle(ChatFormatting.DARK_BLUE, ChatFormatting.BOLD),
            Component.empty(), Component.empty(), Component.empty());
    }

    public static SignText need(final NeedRecord need, final long now)
    {
        final List<String> item = wrap(need.count + " " + need.itemName, LINE_CHARS, 2);
        final Component l1 = Component.literal(item.get(0));
        final Component l2 = Component.literal(item.get(1));
        return switch (need.state)
        {
            case OPEN ->
            {
                final boolean urgent = now - need.createdTick > URGENT_AFTER_TICKS;
                yield lines(DyeColor.BLACK, urgent,
                    keyword("[Need]", urgent ? ChatFormatting.DARK_RED : ChatFormatting.BLUE), l1, l2,
                    Component.literal(fit(need.requesterName, LINE_CHARS - 4 - digits(need.id)) + " #" + need.id));
            }
            case LEARNING -> lines(DyeColor.BLACK, false,
                keyword("[Learning]", ChatFormatting.DARK_GREEN), l1, l2,
                Component.literal(fit(need.claimedBy, LINE_CHARS - 4 - digits(need.id)) + " #" + need.id));
            case DONE -> lines(DyeColor.GRAY, false,
                keyword("[Done]", ChatFormatting.DARK_GRAY), l1, l2,
                Component.literal(fit(need.requesterName, LINE_CHARS - 4 - digits(need.id)) + " #" + need.id));
            case FAILED -> lines(DyeColor.GRAY, false,
                keyword("[Closed]", ChatFormatting.DARK_GRAY), l1, l2, Component.literal("#" + need.id));
        };
    }

    /**
     * @param buildingName translation key or custom name of the building (rendered client-side)
     * @param used         recipes in use
     * @param max          recipe capacity
     */
    public static SignText canMake(final String buildingName, final int used, final int max, final String workerName)
    {
        final boolean full = used >= max;
        return lines(DyeColor.BLACK, false,
            keyword("[Can Make]", ChatFormatting.DARK_GREEN),
            Component.translatable(buildingName),
            full ? Component.literal("FULL " + used + "/" + max).withStyle(ChatFormatting.DARK_RED)
                : Component.literal(used + "/" + max + " recipes"),
            Component.literal(fit(workerName, LINE_CHARS)));
    }

    /** A guard's public notice: [Notice] / hut / "No <item>" / deadline or outcome. */
    public static SignText notice(final String hutKey, final String itemName, final String status)
    {
        return lines(DyeColor.BLACK, false,
            keyword("[Notice]", ChatFormatting.DARK_RED),
            Component.translatable(hutKey),
            Component.literal(fit("No " + itemName, LINE_CHARS)),
            Component.literal(fit(status, LINE_CHARS)).withStyle(ChatFormatting.DARK_GRAY));
    }

    /** An opening: [Hiring] / hut / job / applicants. */
    public static SignText hiring(final String hutKey, final String job, final int applicants)
    {
        return lines(DyeColor.BLACK, false,
            keyword("[Hiring]", ChatFormatting.DARK_AQUA),
            Component.translatable(hutKey),
            Component.literal(fit(job, LINE_CHARS)),
            Component.literal(applicants == 1 ? "1 applicant" : applicants + " applicants").withStyle(ChatFormatting.DARK_GRAY));
    }

    /** A worker looking for its calling: [Seeking] / name / "job, wants" / calling. */
    public static SignText seeking(final String name, final String job, final String calling)
    {
        return lines(DyeColor.BLACK, false,
            keyword("[Seeking]", ChatFormatting.DARK_PURPLE),
            Component.literal(fit(name, LINE_CHARS)),
            Component.literal(fit(job + ", wants", LINE_CHARS)),
            Component.literal(fit(calling, LINE_CHARS)));
    }

    /** A builder's crew: [Crew] / builder / hands (or volunteers while offering) / wage or job size. */
    public static SignText crew(final String builder, final String hands, final String terms)
    {
        return lines(DyeColor.BLACK, false,
            keyword("[Crew]", ChatFormatting.GOLD),
            Component.literal(fit(builder, LINE_CHARS)),
            Component.literal(fit(hands, LINE_CHARS)),
            Component.literal(fit(terms, LINE_CHARS)).withStyle(ChatFormatting.DARK_GRAY));
    }

    public static SignText blank()
    {
        return new SignText();
    }

    public static boolean isAnchorText(final String firstLine)
    {
        return firstLine.trim().equalsIgnoreCase(ANCHOR);
    }

    private static MutableComponent keyword(final String text, final ChatFormatting color)
    {
        return Component.literal(text).withStyle(color, ChatFormatting.BOLD);
    }

    private static SignText lines(final DyeColor color, final boolean glow, final Component... lines)
    {
        SignText text = new SignText().setColor(color).setHasGlowingText(glow);
        for (int i = 0; i < 4; i++)
        {
            text = text.setMessage(i, lines[i]);
        }
        return text;
    }

    private static int digits(final int n)
    {
        return Integer.toString(n).length();
    }

    public static String fit(final String s, final int max)
    {
        return TextLayout.fit(s, max);
    }

    public static List<String> wrap(final String text, final int width, final int lines)
    {
        return TextLayout.wrap(text, width, lines);
    }
}
