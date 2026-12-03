package com.kenmunk.smarternpc;

import com.kenmunk.smarternpc.brain.Calling;
import com.kenmunk.smarternpc.brain.Makeup;
import com.kenmunk.smarternpc.brain.Personality;
import com.kenmunk.smarternpc.brain.WorkDay;
import com.kenmunk.smarternpc.colony.work.RecruitItems;
import com.kenmunk.smarternpc.data.CareerRecord;
import com.kenmunk.smarternpc.mixin.AbstractAISkeletonAccessor;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.entity.ai.workers.AbstractAISkeleton;
import com.minecolonies.core.entity.ai.workers.builder.EntityAIStructureBuilder;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.UUID;

/**
 * In-game checks for Features 2–4 (run with {@code ./gradlew runGameTestServer}): the mixins really are applied to
 * MineColonies' classes, MineColonies' recruitment items were read, and a career record survives saving.
 */
@PrefixGameTestTemplate(false)
public final class FeatureGameTests
{
    private static boolean hasHandler(final Class<?> c, final String part)
    {
        return Arrays.stream(c.getDeclaredMethods()).map(Method::getName).anyMatch(n -> n.contains(part));
    }

    @GameTest(templateNamespace = SmarterNpc.MOD_ID, template = "board_area")
    public static void mixinsAreApplied(final GameTestHelper h)
    {
        h.assertTrue(hasHandler(WorkerBuildingModule.class, "pickHire"), "hiring redirect missing from WorkerBuildingModule");
        h.assertTrue(hasHandler(EntityAIStructureBuilder.class, "crewPlaceSpeed"), "crew place-speed hook missing from the builder AI");
        h.assertTrue(hasHandler(EntityAIStructureBuilder.class, "crewMining"), "crew mining hook missing from the builder AI");
        h.assertTrue(AbstractAISkeletonAccessor.class.isAssignableFrom(AbstractAISkeleton.class), "worker accessor missing");
        h.succeed();
    }

    @GameTest(templateNamespace = SmarterNpc.MOD_ID, template = "board_area")
    public static void recruitmentItemsAreRead(final GameTestHelper h)
    {
        h.assertTrue(RecruitItems.size() > 0, "no MineColonies recruitment items were read (colony/recruitment_items)");
        for (int tier = 1; tier <= 9; tier++)
        {
            h.assertTrue(!RecruitItems.at(tier).isEmpty(), "no recruitment item near tier " + tier);
        }
        h.assertTrue(Calling.ofJob("farmer", "Stamina") == Calling.FIELDS, "callings table not loaded");
        h.succeed();
    }

    /** A colonist puts up its own sign at a board with no free slot, and hiring goes through it. */
    @GameTest(templateNamespace = SmarterNpc.MOD_ID, template = "board_area")
    public static void colonistsPutUpSignsAndHiringGoesOnTheBoard(final GameTestHelper h)
    {
        final net.minecraft.server.level.ServerLevel level = h.getLevel();
        final net.minecraft.core.BlockPos anchorRel = new net.minecraft.core.BlockPos(3, 1, 3);
        h.setBlock(anchorRel, net.minecraft.world.level.block.Blocks.OAK_SIGN.defaultBlockState());
        final net.minecraft.world.level.block.entity.SignBlockEntity anchorSign = h.getBlockEntity(anchorRel);
        anchorSign.setText(new net.minecraft.world.level.block.entity.SignText().setMessage(0, net.minecraft.network.chat.Component.literal("[need board]")),
            true);
        final com.kenmunk.smarternpc.data.SmartNpcData data = new com.kenmunk.smarternpc.data.SmartNpcData();
        final net.minecraft.core.BlockPos anchor = h.absolutePos(anchorRel);
        final int colony = 9998;
        com.kenmunk.smarternpc.board.BoardService.scan(level, colony, anchor, data, level.getGameTime());
        final com.kenmunk.smarternpc.data.BoardRecord board = data.boards.get(
            com.kenmunk.smarternpc.data.SmartNpcData.boardKey(com.kenmunk.smarternpc.board.BoardService.dim(level), anchor));
        h.assertTrue(board != null && board.slots.isEmpty(), "expected a board with no slots of its own");

        // no free slot: put up a new sign
        final net.minecraft.core.BlockPos placed = com.kenmunk.smarternpc.board.SignPlacer.placeAt(level, board,
            new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SPRUCE_SIGN), data);
        h.assertTrue(placed != null && level.getBlockEntity(placed) instanceof net.minecraft.world.level.block.entity.SignBlockEntity,
            "no sign was put up");
        h.assertTrue(Math.abs(placed.getX() - anchor.getX()) <= Config.BOARD_SLOT_RADIUS.get() && Math.abs(placed.getY() - anchor.getY()) <= 1
            && Math.abs(placed.getZ() - anchor.getZ()) <= Config.BOARD_SLOT_RADIUS.get(), "the new sign is not at the board");
        // a hanging sign can't be put up this way
        h.assertTrue(com.kenmunk.smarternpc.board.SignPlacer.placeAt(level, board,
            new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_HANGING_SIGN), data) == null, "a hanging sign was put up");

        // the next scan keeps it as a slot, and a [Hiring] sign goes on it
        com.kenmunk.smarternpc.board.BoardService.scan(level, colony, anchor, data, level.getGameTime());
        h.assertTrue(board.slots.contains(placed), "the new sign did not become a board slot");
        final com.kenmunk.smarternpc.data.SignAssignment hiring = com.kenmunk.smarternpc.data.SignAssignment.hiring(colony, 7, anchor.offset(20, 0, 0));
        final net.minecraft.core.BlockPos posted = com.kenmunk.smarternpc.board.BoardService.post(level, board, hiring,
            com.kenmunk.smarternpc.board.SignTexts.hiring("Fisherman's Hut", "fisherman", 2), data, null);
        h.assertTrue(placed.equals(posted), "the [Hiring] sign did not go on the new slot");
        final net.minecraft.world.level.block.entity.SignBlockEntity s = (net.minecraft.world.level.block.entity.SignBlockEntity) level.getBlockEntity(placed);
        h.assertTrue(com.kenmunk.smarternpc.board.BoardService.line(s.getFrontText(), 0).equals("[Hiring]"), "sign does not read [Hiring]");
        h.assertTrue(placed.equals(com.kenmunk.smarternpc.board.BoardService.find(data, hiring)), "the [Hiring] sign can't be found");
        com.kenmunk.smarternpc.board.BoardService.clearSlot(level, data, placed);
        h.assertTrue(com.kenmunk.smarternpc.board.BoardService.isBlank(s) && com.kenmunk.smarternpc.board.BoardService.find(data, hiring) == null,
            "the [Hiring] sign did not come down");
        h.succeed();
    }

    @GameTest(templateNamespace = SmarterNpc.MOD_ID, template = "board_area")
    public static void careerRecordSurvivesSaving(final GameTestHelper h)
    {
        final UUID id = new UUID(11, 22);
        final CareerRecord r = new CareerRecord(1, 7);
        r.uuid = id;
        r.makeup = Makeup.founder(id);
        r.net = com.kenmunk.smarternpc.brain.PreferenceNet.create(id, r.makeup, Personality.of(id));
        final WorkDay d = new WorkDay(Calling.HERDS, false, 0.6, 0.5, false, 2, 0.6, 1, 0, 0.1, 0, 0.2, 0);
        r.net.learn(d, 0.8, 1.0);
        r.daysAt[Calling.HERDS.ordinal()] = 2;
        r.week.addLast(0.8);
        final CareerRecord loaded = CareerRecord.load(r.save());
        h.assertTrue(loaded.makeup.equals(r.makeup), "makeup changed");
        h.assertTrue(loaded.daysAt[Calling.HERDS.ordinal()] == 2 && loaded.week.size() == 1, "experience lost");
        final double before = r.net.predict(d);
        final double after = com.kenmunk.smarternpc.brain.PreferenceNet.fromBytes(loaded.netBlob,
            com.kenmunk.smarternpc.brain.PreferenceNet.anchorFor(id, loaded.makeup, Personality.of(id))).predict(d);
        h.assertTrue(Math.abs(before - after) < 1e-6, "personal network changed: " + before + " vs " + after);
        h.succeed();
    }
}
