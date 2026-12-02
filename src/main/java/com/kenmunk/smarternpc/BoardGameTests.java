package com.kenmunk.smarternpc;

import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.board.SignTexts;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.NoteRecord;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.kenmunk.smarternpc.notes.BookLayout;
import com.kenmunk.smarternpc.notes.Journals;
import com.kenmunk.smarternpc.notes.Library;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * In-game tests (run with {@code ./gradlew runGameTestServer}). They boot a real server with MineColonies
 * loaded and exercise the sign board against real sign block entities.
 */
@PrefixGameTestTemplate(false)
public final class BoardGameTests
{
    private static final int FAKE_COLONY = 9999;

    @GameTest(templateNamespace = SmarterNpc.MOD_ID, template = "board_area")
    public static void boardFindsSlotsAndWritesSigns(final GameTestHelper h)
    {
        final ServerLevel level = h.getLevel();
        final BlockPos anchorRel = new BlockPos(3, 1, 3);
        h.setBlock(anchorRel, Blocks.OAK_SIGN.defaultBlockState());
        final SignBlockEntity anchorSign = h.getBlockEntity(anchorRel);
        anchorSign.setText(new SignText().setMessage(0, Component.literal("[need board]")), true);
        final List<BlockPos> slotRels = List.of(new BlockPos(1, 1, 3), new BlockPos(5, 1, 3), new BlockPos(3, 1, 1));
        slotRels.forEach(p -> h.setBlock(p, Blocks.OAK_SIGN.defaultBlockState()));
        // a non-blank sign nearby must NOT become a slot
        h.setBlock(new BlockPos(3, 1, 5), Blocks.OAK_SIGN.defaultBlockState());
        final SignBlockEntity other = h.getBlockEntity(new BlockPos(3, 1, 5));
        other.setText(new SignText().setMessage(0, Component.literal("Welcome")), true);

        h.setBlock(new BlockPos(5, 1, 5), Blocks.LECTERN);
        h.setBlock(new BlockPos(1, 1, 1), Blocks.CHISELED_BOOKSHELF);

        final SmartNpcData data = new SmartNpcData();
        final BlockPos anchor = h.absolutePos(anchorRel);
        final long now = level.getGameTime();
        BoardService.scan(level, FAKE_COLONY, anchor, data, now);

        final BoardRecord board = data.boards.get(SmartNpcData.boardKey(BoardService.dim(level), anchor));
        h.assertTrue(board != null, "Board was not discovered from its [Need Board] anchor");
        h.assertTrue(board.slots.size() == 3, "Expected 3 blank slots, found " + board.slots.size());
        h.assertTrue(anchorSign.isWaxed() && line(anchorSign, 0).equals(SignTexts.ANCHOR), "Anchor was not styled and waxed");
        h.assertTrue(h.absolutePos(new BlockPos(5, 1, 5)).equals(board.lecternPos), "The colony-journal lectern next to the board was not found");
        h.assertTrue(board.shelves.size() == 1, "The library shelf next to the board was not found");

        // post a need
        final NeedRecord need = new NeedRecord(17, FAKE_COLONY, UUID.randomUUID(), "Oak Planks", 32, BlockPos.ZERO, 1, "Bob", now);
        data.needs.put(need.id, need);
        h.assertTrue(BoardService.postNeed(level, board, need, data, now), "Posting the need failed");
        final SignBlockEntity needSign = (SignBlockEntity) level.getBlockEntity(need.signPos);
        h.assertTrue("[Need]".equals(line(needSign, 0)), "Line 1 should be [Need], was " + line(needSign, 0));
        h.assertTrue("32 Oak Planks".equals(line(needSign, 1)), "Line 2 should be the item, was " + line(needSign, 1));
        h.assertTrue("Bob #17".equals(line(needSign, 3)), "Line 4 should be requester + id, was " + line(needSign, 3));
        h.assertTrue(needSign.isWaxed(), "Colonist signs should be waxed");

        // same sign moves through its lifecycle
        need.state = NeedRecord.State.LEARNING;
        need.claimedBy = "Alice";
        BoardService.refreshNeedSign(level, need, now);
        h.assertTrue("[Learning]".equals(line(needSign, 0)) && "Alice #17".equals(line(needSign, 3)), "Sign did not switch to [Learning]");

        // sign budget: 3 slots * 0.34 share = one [Can Make] sign at most
        h.assertTrue(BoardService.postCanMake(level, board, FAKE_COLONY, new BlockPos(1, 2, 3),
            SignTexts.canMake("Carpenter", 12, 16, "Alice"), data), "First [Can Make] sign should fit");
        h.assertFalse(BoardService.postCanMake(level, board, FAKE_COLONY, new BlockPos(9, 2, 9),
            SignTexts.canMake("Sawmill", 1, 2, "Carl"), data), "Second [Can Make] sign should exceed the board share");
        h.assertTrue(BoardService.postCanMake(level, board, FAKE_COLONY, new BlockPos(1, 2, 3),
            SignTexts.canMake("Carpenter", 16, 16, "Alice"), data), "Updating a building's own [Can Make] sign should work");

        // a guard's citation posts a [Notice]
        final com.kenmunk.smarternpc.data.Citation citation = new com.kenmunk.smarternpc.data.Citation(4, FAKE_COLONY, new BlockPos(1, 2, 3),
            UUID.randomUUID(), "Pumpkin Pie", "Builder's Hut", "Kitchen", "Gareth", true, now, now + 24000);
        data.citations.put(citation.id, citation);
        h.assertTrue(BoardService.postNotice(level, board, citation, SignTexts.notice("Builder's Hut", "Pumpkin Pie", "by day 2"), data),
            "The notice should fit on the board");
        final SignBlockEntity noticeSign = (SignBlockEntity) level.getBlockEntity(citation.signPos);
        h.assertTrue("[Notice]".equals(line(noticeSign, 0)) && "No Pumpkin Pie".equals(line(noticeSign, 2)), "Notice sign text was wrong");
        BoardService.clearSlot(level, data, citation.signPos);
        h.assertTrue(citation.signPos == null && BoardService.isBlank(noticeSign), "Clearing the notice should free its slot");

        // done -> wiped -> blank slot again
        BoardService.clearSlot(level, data, need.signPos);
        h.assertTrue(BoardService.isBlank(needSign) && !needSign.isWaxed() && need.signPos == null, "Cleared sign should be blank and reusable");

        // breaking the anchor removes the board on the next scan
        h.setBlock(anchorRel, Blocks.AIR);
        BoardService.scan(level, FAKE_COLONY, anchor, data, now);
        h.assertTrue(data.boards.isEmpty(), "Board should be forgotten once its anchor is gone");
        h.succeed();
    }

    @GameTest(templateNamespace = SmarterNpc.MOD_ID, template = "board_area")
    public static void journalsCarryNotesAndFillTheColonyJournal(final GameTestHelper h)
    {
        final ItemStack journal = new ItemStack(Items.WRITABLE_BOOK);
        h.assertTrue(Journals.appendPage(journal, "[Note 1] LEAD Oak Stairs <- 6 Oak Planks (3x3 crafting). -Carl"), "append 1");
        h.assertTrue(Journals.appendPage(journal, "remember to buy carrots"), "a player scribble");
        h.assertTrue(Journals.appendPage(journal, "[Note 2] RESULT Oak Stairs: OK. -Alice"), "append 2");
        h.assertTrue(Journals.noteIds(journal).equals(Set.of(1, 2)), "Expected notes {1,2}, got " + Journals.noteIds(journal));
        Journals.claim(journal, "Carl");
        h.assertTrue("Carl's Journal".equals(journal.getHoverName().getString()), "Journal was not named for its owner");

        // a full book takes no more pages
        final ItemStack full = new ItemStack(Items.WRITABLE_BOOK);
        for (int i = 0; i < 100; i++)
        {
            Journals.appendPage(full, "page " + i);
        }
        h.assertFalse(Journals.hasRoom(full) || Journals.appendPage(full, "[Note 3] overflow"), "A 100-page book should be full");

        // a long note spans several pages, each within the vanilla page limits, and is written all-or-nothing
        final String longText = "KNOWN My Sawmill makes: " + String.join(", ", java.util.Collections.nCopies(30, "Spruce Trapdoor")) + ". -Alice, day 3";
        final NoteRecord longNote = new NoteRecord(5, FAKE_COLONY, NoteRecord.Kind.KNOWN, "", "30 recipes", -1, 3, "Alice", 0, 0, longText);
        final List<String> notePages = longNote.pages();
        h.assertTrue(notePages.size() > 1 && notePages.size() <= NoteRecord.MAX_NOTE_PAGES, "Expected a multi-page note, got " + notePages.size());
        for (final String page : notePages)
        {
            h.assertTrue(BookLayout.fits(page), "Page overflows the book screen: " + page);
        }
        h.assertTrue(notePages.get(1).startsWith("[Note 5 p2]"), "Continuation page should be tagged, was " + notePages.get(1));
        final ItemStack almostFull = new ItemStack(Items.WRITABLE_BOOK);
        for (int i = 0; i < 99; i++)
        {
            Journals.appendPage(almostFull, "page " + i);
        }
        h.assertFalse(Journals.appendNote(almostFull, notePages), "A note must not be split across books");
        h.assertTrue(Journals.pageCount(almostFull) == 99, "A failed write must leave the book untouched");

        // the library: lectern volume + a shelved volume
        final BlockPos lecternRel = new BlockPos(3, 1, 3);
        h.setBlock(lecternRel, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true));
        final LecternBlockEntity lectern = h.getBlockEntity(lecternRel);
        lectern.setBook(new ItemStack(Items.WRITABLE_BOOK));
        h.setBlock(new BlockPos(1, 1, 3), Blocks.CHISELED_BOOKSHELF);
        final BoardRecord board = new BoardRecord(BoardService.dim(h.getLevel()), h.absolutePos(new BlockPos(3, 1, 1)), FAKE_COLONY);
        board.lecternPos = h.absolutePos(lecternRel);
        board.shelves.add(h.absolutePos(new BlockPos(1, 1, 3)));

        final ItemStack colonyBook = lectern.getBook().copy();
        final Set<Integer> inLibrary = new java.util.HashSet<>();
        h.assertTrue(Journals.copyNotes(colonyBook, Journals.notePages(journal), inLibrary) == 2, "Both notes should be copied");
        h.assertTrue(Journals.copyNotes(colonyBook, Journals.notePages(journal), inLibrary) == 0, "Copying again must not duplicate notes");
        Library.placeOnLectern(h.getLevel(), lectern, colonyBook);
        final ItemStack volume = new ItemStack(Items.WRITABLE_BOOK);
        Journals.appendNote(volume, notePages);
        h.assertTrue(Library.shelve(h.getLevel(), board, volume), "A volume should fit on the chiseled bookshelf");
        h.assertTrue(Library.books(h.getLevel(), board).size() == 2, "Library should hold the lectern book and the shelved volume");
        h.assertTrue(Library.noteIds(h.getLevel(), board).equals(Set.of(1, 2, 5)), "Library should know notes {1,2,5}, got "
            + Library.noteIds(h.getLevel(), board));
        h.assertTrue(Journals.notePages(volume).get(5).size() == notePages.size(), "All pages of note 5 should be grouped together");

        // a signed (written) copy is still readable
        final ItemStack signed = new ItemStack(Items.WRITTEN_BOOK);
        signed.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Notes"), "Carl", 0,
            List.of(Filterable.passThrough(Component.literal("[Note 7] LEAD Bread <- 3 Wheat. -Carl"))), true));
        h.assertTrue(Journals.noteIds(signed).equals(Set.of(7)), "Notes in a signed book should be readable");

        // a KNOWN note covers several items and survives a save/load
        final NoteRecord known = new NoteRecord(8, FAKE_COLONY, NoteRecord.Kind.KNOWN, "", "2 recipes", -1, 3, "Alice", 0, 0,
            "KNOWN My Sawmill makes: Oak Stairs, Oak Fence. -Alice, day 0");
        known.items.addAll(List.of("minecraft:oak_stairs", "minecraft:oak_fence"));
        final NoteRecord loaded = NoteRecord.load(known.save());
        h.assertTrue(loaded.kind == NoteRecord.Kind.KNOWN && loaded.covers("minecraft:oak_fence") && !loaded.covers("minecraft:bread"),
            "KNOWN note lost its items on save/load: " + loaded.items);
        h.succeed();
    }

    private static String line(final SignBlockEntity sign, final int i)
    {
        return BoardService.line(sign.getFrontText(), i);
    }
}
