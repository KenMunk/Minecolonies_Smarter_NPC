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
        RESULT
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
        return n;
    }
}
