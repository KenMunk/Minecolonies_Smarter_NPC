package com.kenmunk.smarternpc.notes;

import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.colony.CitizenChat;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.NoteRecord;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.Stack;
import com.minecolonies.api.inventory.InventoryCitizen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Experiment journals: colonists write notes into a real book and quill, copy them into the colony journal on the
 * board's lectern, and mention them in chat. Knowledge moves only through those channels and stays within a colony.
 */
public final class NoteService
{
    private static final long BOOK_REQUEST_COOLDOWN = 6000;
    private final SmartNpcRuntime rt;
    private final Map<String, Long> lastBookRequest = new HashMap<>();

    public NoteService(final SmartNpcRuntime rt)
    {
        this.rt = rt;
    }

    public static String itemId(final ItemStack stack)
    {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    public static String itemId(final Item item)
    {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    // ---- writing ----

    /**
     * Records a note by {@code author}. The author knows it at once; it reaches others only once written
     * into a book (now, if the author has a journal; otherwise when one arrives).
     */
    public NoteRecord write(final IColony colony, final ICitizenData author, final NoteRecord.Kind kind, final String itemId,
        final String itemName, final int needId, final int outcome, final String text, final long now)
    {
        final SmartNpcData data = rt.data();
        final long day = now / 24000L;
        final NoteRecord note = new NoteRecord(data.nextNoteId++, colony.getID(), kind, itemId, itemName, needId, author.getId(),
            author.getName(), now, outcome, kind.name() + " " + text + " -" + author.getName() + ", day " + day);
        data.notes.put(note.id, note);
        rt.knowledge().learnNote(colony.getID(), author.getId(), note.id);
        data.setDirty();
        flush(author, now);
        SmarterNpc.LOGGER.info("[smarternpc] {} noted: {}", author.getName(), note.pageText());
        return note;
    }

    /** Writes the author's unwritten notes into its journal, fetching or requesting a book if needed. */
    public void flush(final ICitizenData citizen, final long now)
    {
        final List<NoteRecord> pending = new ArrayList<>();
        for (final NoteRecord n : rt.data().notes.values())
        {
            if (!n.written && n.authorId == citizen.getId() && n.colonyId == citizen.getColony().getID())
            {
                pending.add(n);
            }
        }
        final InventoryCitizen inv = citizen.getInventory();
        int slot = findJournal(citizen);
        if (slot >= 0)
        {
            // carrying the journal means knowing what's in it
            readBook(citizen, inv.getStackInSlot(slot));
        }
        for (final NoteRecord n : pending)
        {
            if (slot < 0 || !Journals.hasRoom(inv.getStackInSlot(slot)))
            {
                slot = findJournal(citizen);
            }
            if (slot < 0)
            {
                requestBook(citizen, now);
                return;
            }
            final ItemStack book = inv.getStackInSlot(slot).copy();
            Journals.claim(book, citizen.getName());
            if (Journals.appendPage(book, n.pageText()))
            {
                inv.setStackInSlot(slot, book);
                n.written = true;
                rt.data().setDirty();
            }
        }
    }

    /**
     * The slot of a book and quill with room in the citizen's inventory. A book sitting in the citizen's own hut
     * (e.g. a delivered request, or dumped there by the work AI) is picked up first.
     *
     * @return slot index, or -1
     */
    public int findJournal(final ICitizenData citizen)
    {
        final InventoryCitizen inv = citizen.getInventory();
        int any = -1;
        for (int i = 0; i < inv.getSlots(); i++)
        {
            final ItemStack s = inv.getStackInSlot(i);
            if (Journals.hasRoom(s))
            {
                if (s.getHoverName().getString().startsWith(citizen.getName()))
                {
                    return i;
                }
                if (any < 0)
                {
                    any = i;
                }
            }
        }
        if (any >= 0)
        {
            return any;
        }
        final IBuilding work = citizen.getWorkBuilding();
        if (work == null)
        {
            return -1;
        }
        for (final IItemHandler h : work.getHandlers())
        {
            for (int i = 0; i < h.getSlots(); i++)
            {
                if (Journals.hasRoom(h.getStackInSlot(i)))
                {
                    final ItemStack taken = h.extractItem(i, 1, false);
                    final ItemStack left = ItemHandlerHelper.insertItemStacked(inv, taken, false);
                    if (!left.isEmpty())
                    {
                        h.insertItem(i, left, false); // inventory full: put it back
                        continue;
                    }
                    for (int j = 0; j < inv.getSlots(); j++)
                    {
                        if (Journals.hasRoom(inv.getStackInSlot(j)))
                        {
                            return j;
                        }
                    }
                }
            }
        }
        return -1;
    }

    /** Asks for a book and quill through the MineColonies request system (warehouse, crafter, then player). */
    private void requestBook(final ICitizenData citizen, final long now)
    {
        final IBuilding work = citizen.getWorkBuilding();
        if (work == null)
        {
            return;
        }
        final String key = SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId());
        if (now - lastBookRequest.getOrDefault(key, Long.MIN_VALUE / 2) < BOOK_REQUEST_COOLDOWN)
        {
            return;
        }
        for (final IRequest<?> r : work.getOpenRequests(citizen.getId()))
        {
            if (r.getRequest() instanceof Stack s && s.getStack().is(Items.WRITABLE_BOOK))
            {
                return; // already asked
            }
        }
        lastBookRequest.put(key, now);
        try
        {
            work.createRequest(citizen, new Stack(new ItemStack(Items.WRITABLE_BOOK), 1, 1), true);
            SmarterNpc.LOGGER.info("[smarternpc] {} requested a book and quill for their journal", citizen.getName());
        }
        catch (final RuntimeException e)
        {
            SmarterNpc.LOGGER.warn("[smarternpc] Could not request a book and quill for {}", citizen.getName(), e);
        }
    }

    // ---- reading ----

    /** Learns every same-colony note in the book. LEADs also make the reader aware of the need they're about. */
    public int readBook(final ICitizenData reader, final ItemStack book)
    {
        int learned = 0;
        final int colonyId = reader.getColony().getID();
        for (final int id : Journals.noteIds(book))
        {
            final NoteRecord n = rt.data().notes.get(id);
            if (n != null && n.colonyId == colonyId && hear(reader, n))
            {
                learned++;
            }
        }
        return learned;
    }

    /** The reader takes in one note (read or heard). @return true if it was new */
    public boolean hear(final ICitizenData reader, final NoteRecord n)
    {
        final int colonyId = reader.getColony().getID();
        if (n.colonyId != colonyId || !rt.knowledge().learnNote(colonyId, reader.getId(), n.id))
        {
            return false;
        }
        if (n.kind == NoteRecord.Kind.LEAD)
        {
            final NeedRecord need = rt.data().needs.get(n.needId);
            if (need != null && need.isActive())
            {
                rt.knowledge().learnNeed(colonyId, reader.getId(), need.id);
            }
        }
        return true;
    }

    /** At the board: copy the citizen's journal pages into the lectern's colony journal, then read it. */
    public void visitLectern(final ServerLevel level, final ICitizenData citizen, final LecternBlockEntity lectern, final boolean study)
    {
        final int slot = findJournal(citizen);
        if (slot >= 0)
        {
            final List<String> mine = new ArrayList<>();
            for (final String page : Journals.pages(citizen.getInventory().getStackInSlot(slot)))
            {
                if (page.startsWith("[Note "))
                {
                    mine.add(page);
                }
            }
            final int added = Journals.copyToLectern(lectern, mine);
            if (added > 0)
            {
                SmarterNpc.LOGGER.info("[smarternpc] {} copied {} note(s) into the colony journal", citizen.getName(), added);
            }
        }
        if (study && lectern.hasBook())
        {
            readBook(citizen, lectern.getBook());
        }
    }

    // ---- what the notes say ----

    /** What a citizen's known notes say about recipes for an item. */
    public record Evidence(double outcome, int count)
    {
        public static final Evidence NONE = new Evidence(0, 0);
    }

    public Evidence evidence(final ICitizenData citizen, final String itemId)
    {
        final Set<Integer> known = rt.knowledge().notesOf(citizen.getColony().getID(), citizen.getId());
        double sum = 0;
        int results = 0;
        int count = 0;
        for (final int id : known)
        {
            final NoteRecord n = rt.data().notes.get(id);
            if (n == null || !n.itemId.equals(itemId))
            {
                continue;
            }
            count++;
            if (n.kind == NoteRecord.Kind.RESULT)
            {
                sum += n.outcome;
                results++;
            }
        }
        return count == 0 ? Evidence.NONE : new Evidence(results == 0 ? 0 : sum / results, count);
    }

    /** LEAD notes the citizen knows for an item, newest first. */
    public List<NoteRecord> leadsFor(final ICitizenData citizen, final String itemId)
    {
        final List<NoteRecord> out = new ArrayList<>();
        for (final int id : rt.knowledge().notesOf(citizen.getColony().getID(), citizen.getId()))
        {
            final NoteRecord n = rt.data().notes.get(id);
            if (n != null && n.kind == NoteRecord.Kind.LEAD && n.itemId.equals(itemId))
            {
                out.add(n);
            }
        }
        out.sort((a, b) -> Integer.compare(b.id, a.id));
        return out;
    }

    /** Speaks a note aloud; everyone within talk range learns it. */
    public void mention(final ServerLevel level, final ICitizenData speaker, final NoteRecord note, final List<ICitizenData> listeners)
    {
        CitizenChat.say(level, speaker, CitizenChat.line(rt.personality(speaker), "notes", Component.literal(note.text)));
        for (final ICitizenData l : listeners)
        {
            hear(l, note);
        }
    }

    public boolean hasAuthoredLead(final int colonyId, final int citizenId, final int needId)
    {
        return rt.data().notes.values().stream()
            .anyMatch(n -> n.kind == NoteRecord.Kind.LEAD && n.colonyId == colonyId && n.authorId == citizenId && n.needId == needId);
    }

    public void clear()
    {
        lastBookRequest.clear();
    }
}
