package com.kenmunk.smarternpc;

import com.kenmunk.smarternpc.board.BoardService;
import com.kenmunk.smarternpc.board.SignTexts;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.SmartNpcData;
import com.kenmunk.smarternpc.notes.Journals;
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

        final SmartNpcData data = new SmartNpcData();
        final BlockPos anchor = h.absolutePos(anchorRel);
        final long now = level.getGameTime();
        BoardService.scan(level, FAKE_COLONY, anchor, data, now);

        final BoardRecord board = data.boards.get(SmartNpcData.boardKey(BoardService.dim(level), anchor));
        h.assertTrue(board != null, "Board was not discovered from its [Need Board] anchor");
        h.assertTrue(board.slots.size() == 3, "Expected 3 blank slots, found " + board.slots.size());
        h.assertTrue(anchorSign.isWaxed() && line(anchorSign, 0).equals(SignTexts.ANCHOR), "Anchor was not styled and waxed");
        h.assertTrue(h.absolutePos(new BlockPos(5, 1, 5)).equals(board.lecternPos), "The colony-journal lectern next to the board was not found");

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

        // the colony journal on a lectern
        final BlockPos lecternRel = new BlockPos(3, 1, 3);
        h.setBlock(lecternRel, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true));
        final LecternBlockEntity lectern = h.getBlockEntity(lecternRel);
        lectern.setBook(new ItemStack(Items.WRITABLE_BOOK));
        final List<String> pages = Journals.pages(journal).stream().filter(p -> p.startsWith("[Note ")).toList();
        h.assertTrue(Journals.copyToLectern(lectern, pages) == 2, "Both notes should be copied into the colony journal");
        h.assertTrue(Journals.copyToLectern(lectern, pages) == 0, "Copying again must not duplicate pages");
        h.assertTrue(Journals.noteIds(lectern.getBook()).equals(Set.of(1, 2)), "Colony journal should hold notes {1,2}");
        h.assertTrue("Colony Journal".equals(lectern.getBook().getHoverName().getString()), "Lectern book should be named Colony Journal");

        // a signed (written) copy is still readable
        final ItemStack signed = new ItemStack(Items.WRITTEN_BOOK);
        signed.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Notes"), "Carl", 0,
            List.of(Filterable.passThrough(Component.literal("[Note 7] LEAD Bread <- 3 Wheat. -Carl"))), true));
        h.assertTrue(Journals.noteIds(signed).equals(Set.of(7)), "Notes in a signed book should be readable");
        h.succeed();
    }

    private static String line(final SignBlockEntity sign, final int i)
    {
        return BoardService.line(sign.getFrontText(), i);
    }
}
