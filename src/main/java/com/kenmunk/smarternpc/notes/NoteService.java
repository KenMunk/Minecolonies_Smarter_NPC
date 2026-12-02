package com.kenmunk.smarternpc.notes;

import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.colony.CitizenChat;
import com.kenmunk.smarternpc.colony.PeerReview;
import com.kenmunk.smarternpc.colony.RecipeOptions;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.NoteRecord;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.crafting.IRecipeStorage;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.Stack;
import com.minecolonies.api.inventory.InventoryCitizen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
    /** How often a crafter re-checks its hut's recipe list for recipes it hasn't noted yet. */
    private static final long STOCKTAKE_INTERVAL = 1200;
    /** Most pages one KNOWN note may take; a longer recipe list continues in another note. */
    private static final int KNOWN_MAX_PAGES = 3;
    private final Map<String, Long> lastStocktake = new HashMap<>();
    private final Map<String, Long> lastFullWarning = new HashMap<>();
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
        return write(colony, author, kind, itemId, itemName, needId, outcome, text, List.of(), now);
    }

    private NoteRecord write(final IColony colony, final ICitizenData author, final NoteRecord.Kind kind, final String itemId,
        final String itemName, final int needId, final int outcome, final String text, final List<String> items, final long now)
    {
        final SmartNpcData data = rt.data();
        final long day = now / 24000L;
        final NoteRecord note = new NoteRecord(data.nextNoteId++, colony.getID(), kind, itemId, itemName, needId, author.getId(),
            author.getName(), now, outcome, kind.name() + " " + text + " -" + author.getName() + ", day " + day);
        note.items.addAll(items);
        data.notes.put(note.id, note);
        rt.knowledge().learnNote(colony.getID(), author.getId(), note.id);
        data.setDirty();
        flush(author, now);
        SmarterNpc.LOGGER.info("[smarternpc] {} noted: {}", author.getName(), note.pageText());
        return note;
    }

    /**
     * A crafter takes stock of the recipes its hut already knows (taught by the player, or learned before this mod
     * was watching) and writes the ones it hasn't noted yet into KNOWN notes, one page per batch.
     *
     * @return notes written
     */
    public int takeStock(final ICitizenData citizen, final long now, final boolean force)
    {
        final IBuilding work = citizen.getWorkBuilding();
        if (work == null)
        {
            return 0;
        }
        final List<ICraftingBuildingModule> modules = RecipeOptions.craftingModules(work);
        if (modules.isEmpty())
        {
            return 0;
        }
        final String key = SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId());
        if (!force && now - lastStocktake.getOrDefault(key, Long.MIN_VALUE / 2) < STOCKTAKE_INTERVAL)
        {
            return 0;
        }
        lastStocktake.put(key, now);

        // what this citizen has already written down
        final Set<String> noted = new HashSet<>();
        for (final NoteRecord n : rt.data().notes.values())
        {
            if (n.colonyId == citizen.getColony().getID() && n.authorId == citizen.getId()
                && (n.kind == NoteRecord.Kind.KNOWN || n.kind == NoteRecord.Kind.LEARNED))
            {
                noted.add(n.itemId);
                noted.addAll(n.items);
            }
        }
        final Map<String, String> fresh = new LinkedHashMap<>();
        for (final ICraftingBuildingModule m : modules)
        {
            for (final IToken<?> t : m.getRecipes())
            {
                final IRecipeStorage s = IColonyManager.getInstance().getRecipeManager().getRecipe(t);
                if (s == null || s.getPrimaryOutput().isEmpty())
                {
                    continue;
                }
                final String id = itemId(s.getPrimaryOutput());
                if (!noted.contains(id))
                {
                    fresh.putIfAbsent(id, s.getPrimaryOutput().getHoverName().getString());
                }
            }
        }
        if (fresh.isEmpty())
        {
            return 0;
        }
        final String hut = Component.translatable(work.getBuildingDisplayName()).getString();
        final String head = "My " + hut + " " + (noted.isEmpty() ? "makes: " : "also makes: ");
        int written = 0;
        final List<String> ids = new ArrayList<>();
        final StringBuilder sb = new StringBuilder(head);
        for (final Map.Entry<String, String> e : fresh.entrySet())
        {
            if (!ids.isEmpty() && !fitsKnown(sb + ", " + e.getValue() + ".", citizen))
            {
                writeKnown(citizen, sb, ids, now);
                written++;
                ids.clear();
                sb.setLength(0);
                sb.append(head);
            }
            sb.append(ids.isEmpty() ? "" : ", ").append(e.getValue());
            ids.add(e.getKey());
        }
        writeKnown(citizen, sb, ids, now);
        return written + 1;
    }

    /** Would this KNOWN text, with tag and signature, fit in {@link #KNOWN_MAX_PAGES} pages? */
    private static boolean fitsKnown(final String text, final ICitizenData citizen)
    {
        final String full = "KNOWN " + text + " -" + citizen.getName() + ", day 99999";
        return BookLayout.pages("[Note 99999]", full, p -> "[Note 99999 p" + p + "]").size() <= KNOWN_MAX_PAGES;
    }

    private void writeKnown(final ICitizenData citizen, final StringBuilder text, final List<String> ids, final long now)
    {
        write(citizen.getColony(), citizen, NoteRecord.Kind.KNOWN, "", ids.size() + " recipes", -1, 0, text + ".", List.copyOf(ids), now);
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
        // carrying journals means knowing what's in them
        for (int i = 0; i < inv.getSlots(); i++)
        {
            if (Journals.isBook(inv.getStackInSlot(i)))
            {
                readBook(citizen, inv.getStackInSlot(i));
            }
        }
        int slot = -1;
        for (final NoteRecord n : pending)
        {
            final List<String> pages = n.pages();
            if (slot < 0 || !Journals.hasRoomFor(inv.getStackInSlot(slot), pages.size()))
            {
                slot = findJournal(citizen);
            }
            if (slot < 0)
            {
                requestBook(citizen, now);
                return;
            }
            final ItemStack book = inv.getStackInSlot(slot).copy();
            if (!book.has(DataComponents.CUSTOM_NAME))
            {
                Journals.claim(book, citizen.getName(), rt.data().nextVolume(journalKey(citizen)));
            }
            if (Journals.appendNote(book, pages))
            {
                inv.setStackInSlot(slot, book);
                n.written = true;
                rt.data().setDirty();
            }
        }
    }

    private static String journalKey(final ICitizenData citizen)
    {
        return "journal:" + SmartNpcData.citizenKey(citizen.getColony().getID(), citizen.getId());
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
        requestBook(citizen, now, false);
    }

    private void requestBook(final ICitizenData citizen, final long now, final boolean forLibrary)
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
            SmarterNpc.LOGGER.info("[smarternpc] {} requested a book and quill {}", citizen.getName(),
                forLibrary ? "to start a new colony journal volume" : "for their journal");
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
        if (n.kind == NoteRecord.Kind.LEARNED)
        {
            PeerReview.consider(rt, reader, n);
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

    /**
     * At the board's library: shelve full journals, add this citizen's notes to the colony journal (starting a new
     * volume when the current one is full), and when studying, read every volume.
     */
    public void visitLibrary(final ServerLevel level, final ICitizenData citizen, final BoardRecord board, final boolean study, final long now)
    {
        shelveRetired(level, citizen, board, now);

        final LecternBlockEntity lectern = Library.lectern(level, board);
        if (lectern != null)
        {
            final Set<Integer> inLibrary = Library.noteIds(level, board);
            final Map<Integer, List<String>> mine = new LinkedHashMap<>();
            final InventoryCitizen inv = citizen.getInventory();
            for (int i = 0; i < inv.getSlots(); i++)
            {
                for (final Map.Entry<Integer, List<String>> e : Journals.notePages(inv.getStackInSlot(i)).entrySet())
                {
                    final NoteRecord n = rt.data().notes.get(e.getKey());
                    if (n != null && n.colonyId == citizen.getColony().getID() && !inLibrary.contains(e.getKey()))
                    {
                        mine.putIfAbsent(e.getKey(), e.getValue());
                    }
                }
            }
            if (!mine.isEmpty())
            {
                copyIntoColonyJournal(level, citizen, board, lectern, mine, inLibrary, now);
            }
        }

        if (study)
        {
            int learned = 0;
            for (final ItemStack book : Library.books(level, board))
            {
                learned += readBook(citizen, book);
            }
            if (learned > 0)
            {
                SmarterNpc.LOGGER.info("[smarternpc] {} read {} new note(s) in the library", citizen.getName(), learned);
            }
        }
    }

    private void copyIntoColonyJournal(final ServerLevel level, final ICitizenData citizen, final BoardRecord board,
        final LecternBlockEntity lectern, final Map<Integer, List<String>> mine, final Set<Integer> inLibrary, final long now)
    {
        final String colonyKey = "colony:" + citizen.getColony().getID();
        int added = 0;
        if (lectern.hasBook() && Journals.isWritable(lectern.getBook()))
        {
            final ItemStack book = lectern.getBook().copy();
            added = Journals.copyNotes(book, mine, inLibrary);
            if (added > 0)
            {
                if (!book.has(DataComponents.CUSTOM_NAME))
                {
                    book.set(DataComponents.CUSTOM_NAME, Component.literal(colonyJournalName(rt.data().nextVolume(colonyKey))));
                }
                Library.placeOnLectern(level, lectern, book);
            }
        }
        if (inLibrary.containsAll(mine.keySet()))
        {
            log(citizen, added);
            return;
        }
        // the colony journal is full (or missing): start a new volume with a spare book and quill
        final ItemStack spare = takeSpare(citizen);
        if (spare.isEmpty())
        {
            requestBook(citizen, now, true);
            log(citizen, added);
            return;
        }
        if (lectern.hasBook() && !Library.shelve(level, board, lectern.getBook()))
        {
            ItemHandlerHelper.insertItemStacked(citizen.getInventory(), spare, false);
            libraryFull(level, citizen, board, now);
            log(citizen, added);
            return;
        }
        spare.set(DataComponents.CUSTOM_NAME, Component.literal(colonyJournalName(rt.data().nextVolume(colonyKey))));
        added += Journals.copyNotes(spare, mine, inLibrary);
        Library.placeOnLectern(level, lectern, spare);
        SmarterNpc.LOGGER.info("[smarternpc] {} shelved the full colony journal and started {}", citizen.getName(),
            spare.getHoverName().getString());
        log(citizen, added);
    }

    private static String colonyJournalName(final int volume)
    {
        return volume <= 1 ? "Colony Journal" : "Colony Journal, Vol. " + volume;
    }

    private static void log(final ICitizenData citizen, final int added)
    {
        if (added > 0)
        {
            SmarterNpc.LOGGER.info("[smarternpc] {} copied {} note(s) into the colony journal", citizen.getName(), added);
        }
    }

    /** Full personal journals (carried, or left in the citizen's hut) go on the library shelves. */
    private void shelveRetired(final ServerLevel level, final ICitizenData citizen, final BoardRecord board, final long now)
    {
        final List<IItemHandler> sources = new ArrayList<>();
        sources.add(citizen.getInventory());
        if (citizen.getWorkBuilding() != null)
        {
            sources.addAll(citizen.getWorkBuilding().getHandlers());
        }
        for (final IItemHandler h : sources)
        {
            for (int i = 0; i < h.getSlots(); i++)
            {
                final ItemStack s = h.getStackInSlot(i);
                if (!Journals.isRetired(s) || !Journals.isNamed(s, citizen.getName()))
                {
                    continue;
                }
                if (!Library.shelve(level, board, s))
                {
                    libraryFull(level, citizen, board, now);
                    return;
                }
                h.extractItem(i, 1, false);
                SmarterNpc.LOGGER.info("[smarternpc] {} shelved {} in the colony library", citizen.getName(), s.getHoverName().getString());
            }
        }
    }

    /** A blank book and quill the citizen can spare: one beyond its own journal with room. */
    private ItemStack takeSpare(final ICitizenData citizen)
    {
        final InventoryCitizen inv = citizen.getInventory();
        int journals = 0;
        int blank = -1;
        for (int i = 0; i < inv.getSlots(); i++)
        {
            final ItemStack s = inv.getStackInSlot(i);
            if (Journals.hasRoom(s))
            {
                journals += s.getCount();
                if (blank < 0 && Journals.isBlank(s))
                {
                    blank = i;
                }
            }
        }
        if (blank >= 0 && journals >= 2)
        {
            return inv.extractItem(blank, 1, false);
        }
        if (journals >= 1 && citizen.getWorkBuilding() != null)
        {
            for (final IItemHandler h : citizen.getWorkBuilding().getHandlers())
            {
                for (int i = 0; i < h.getSlots(); i++)
                {
                    if (Journals.isBlank(h.getStackInSlot(i)))
                    {
                        return h.extractItem(i, 1, false);
                    }
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private void libraryFull(final ServerLevel level, final ICitizenData citizen, final BoardRecord board, final long now)
    {
        final String key = SmartNpcData.boardKey(board.dimension, board.anchor);
        if (now - lastFullWarning.getOrDefault(key, Long.MIN_VALUE / 2) < 24000)
        {
            return;
        }
        lastFullWarning.put(key, now);
        SmarterNpc.LOGGER.info("[smarternpc] The library at {} is full: place more chiseled bookshelves near the board", board.anchor);
        CitizenChat.say(level, citizen, CitizenChat.line(rt.personality(citizen), "libraryfull"));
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
            if (n == null || !n.covers(itemId))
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

    /** The note a citizen would speak up with when someone asks for an item: a LEAD first, else a KNOWN. */
    @Nullable
    public NoteRecord noteToShare(final ICitizenData citizen, final String itemId)
    {
        final List<NoteRecord> leads = leadsFor(citizen, itemId);
        if (!leads.isEmpty())
        {
            return leads.get(0);
        }
        NoteRecord best = null;
        for (final int id : rt.knowledge().notesOf(citizen.getColony().getID(), citizen.getId()))
        {
            final NoteRecord n = rt.data().notes.get(id);
            if (n != null && n.kind == NoteRecord.Kind.KNOWN && n.items.contains(itemId) && (best == null || n.id > best.id))
            {
                best = n;
            }
        }
        return best;
    }

    /** Speaks a note aloud; everyone within talk range learns it. */
    public void mention(final ServerLevel level, final ICitizenData speaker, final NoteRecord note, final List<ICitizenData> listeners)
    {
        CitizenChat.say(level, speaker, CitizenChat.line(rt.personality(speaker), "notes", Component.literal(note.text))
            .append(CitizenChat.thanksButton(speaker)));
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
        lastStocktake.clear();
        lastFullWarning.clear();
    }
}
