package com.kenmunk.smarternpc.data;

import net.minecraft.nbt.CompoundTag;

/**
 * One experiment note. The facts are saved here; the {@link #text} goes on a book page tagged
 * {@code [Note id]}. Other colonists learn a note only by reading a page carrying that tag, or by hearing it in chat.
 */
public final class NoteRecord
{
    public enum Kind
    {
        /** "This item can be crafted like this, but not by my building." */
        LEAD,
        /** "I learned this recipe." */
        LEARNED,
        /** "Here's how it went." */
        RESULT,
        /** "My building already makes these." Covers several items, listed in {@link #items}. */
        KNOWN
    }

    public final int id;
    public final int colonyId;
    public final Kind kind;
    /** Registry id of the item the note is about, for matching later needs and options. */
    public final String itemId;
    public final String itemName;
    public final int needId;
    public final int authorId;
    public final String authorName;
    public final long tick;
    /** RESULT: +1 worked, -1 failed/undone. Others: 0. */
    public final int outcome;
    public final String text;
    /** KNOWN: registry ids of every item the note covers. Others: empty ({@link #itemId} is used). */
    public final java.util.List<String> items = new java.util.ArrayList<>();
    /** True once the author has written it into a book. Until then it exists only in the author's head. */
    public boolean written;

    public NoteRecord(final int id, final int colonyId, final Kind kind, final String itemId, final String itemName, final int needId,
        final int authorId, final String authorName, final long tick, final int outcome, final String text)
    {
        this.id = id;
        this.colonyId = colonyId;
        this.kind = kind;
        this.itemId = itemId;
        this.itemName = itemName;
        this.needId = needId;
        this.authorId = authorId;
        this.authorName = authorName;
        this.tick = tick;
        this.outcome = outcome;
        this.text = text;
    }

    /** True if this note is about {@code id}. */
    public boolean covers(final String id)
    {
        return itemId.equals(id) || items.contains(id);
    }

    /** Most pages one note may take (see {@code Journals.ROOM_RESERVE}); longer notes are cut. */
    public static final int MAX_NOTE_PAGES = 4;

    /**
     * The note laid out on book pages that respect the vanilla page size: the first page is tagged {@code [Note id]},
     * later ones {@code [Note id pN]}.
     */
    public java.util.List<String> pages()
    {
        final java.util.List<String> pages = com.kenmunk.smarternpc.notes.BookLayout.pages("[Note " + id + "]", text,
            p -> "[Note " + id + " p" + p + "]");
        return pages.size() <= MAX_NOTE_PAGES ? pages : java.util.List.copyOf(pages.subList(0, MAX_NOTE_PAGES));
    }

    /** The page text, starting with the tag that lets colonists (and the mod) recognize it. */
    public String pageText()
    {
        return "[Note " + id + "] " + text;
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putInt("id", id);
        t.putInt("colony", colonyId);
        t.putString("kind", kind.name());
        t.putString("itemId", itemId);
        t.putString("item", itemName);
        t.putInt("need", needId);
        t.putInt("author", authorId);
        t.putString("authorName", authorName);
        t.putLong("tick", tick);
        t.putInt("outcome", outcome);
        t.putString("text", text);
        t.putBoolean("written", written);
        if (!items.isEmpty())
        {
            final net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
            items.forEach(i -> list.add(net.minecraft.nbt.StringTag.valueOf(i)));
            t.put("items", list);
        }
        return t;
    }

    public static NoteRecord load(final CompoundTag t)
    {
        Kind kind;
        try
        {
            kind = Kind.valueOf(t.getString("kind"));
        }
        catch (final IllegalArgumentException e)
        {
            kind = Kind.LEAD;
        }
        final NoteRecord n = new NoteRecord(t.getInt("id"), t.getInt("colony"), kind, t.getString("itemId"), t.getString("item"),
            t.getInt("need"), t.getInt("author"), t.getString("authorName"), t.getLong("tick"), t.getInt("outcome"), t.getString("text"));
        n.written = t.getBoolean("written");
        final net.minecraft.nbt.ListTag list = t.getList("items", net.minecraft.nbt.Tag.TAG_STRING);
        for (int i = 0; i < list.size(); i++)
        {
            n.items.add(list.getString(i));
        }
        return n;
    }
}
