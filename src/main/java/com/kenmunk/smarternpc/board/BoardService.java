package com.kenmunk.smarternpc.board;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.data.BoardRecord;
import com.kenmunk.smarternpc.data.NeedRecord;
import com.kenmunk.smarternpc.data.SignAssignment;
import com.kenmunk.smarternpc.data.SmartNpcData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.chunk.LevelChunk;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Need Boards made of real signs. The player places a sign reading {@code [Need Board]} (the anchor) and blank
 * signs near it (the slots). Colonists only ever write on those blank signs; they never place or break blocks.
 */
public final class BoardService
{
    private BoardService()
    {
    }

    public static String dim(final ServerLevel level)
    {
        return level.dimension().location().toString();
    }

    // ---- discovery ----

    /**
     * Scans loaded chunks around {@code center} for anchor signs, registers new boards for the colony,
     * refreshes slots, and drops boards whose anchor is gone.
     */
    public static void scan(final ServerLevel level, final int colonyId, final BlockPos center, final SmartNpcData data, final long now)
    {
        final String dim = dim(level);
        final int r = Config.BOARD_SCAN_CHUNK_RADIUS.get();
        final int cx = center.getX() >> 4;
        final int cz = center.getZ() >> 4;
        final Set<BlockPos> anchorsFound = new HashSet<>();
        final Set<Long> scannedChunks = new HashSet<>();

        for (int x = cx - r; x <= cx + r; x++)
        {
            for (int z = cz - r; z <= cz + r; z++)
            {
                final LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null)
                {
                    continue;
                }
                scannedChunks.add(chunk.getPos().toLong());
                for (final BlockEntity be : chunk.getBlockEntities().values())
                {
                    if (be instanceof SignBlockEntity sign && SignTexts.isAnchorText(line(sign.getFrontText(), 0)))
                    {
                        anchorsFound.add(sign.getBlockPos().immutable());
                    }
                }
            }
        }

        for (final BlockPos anchor : anchorsFound)
        {
            final String key = SmartNpcData.boardKey(dim, anchor);
            final BoardRecord board = data.boards.computeIfAbsent(key, k -> new BoardRecord(dim, anchor, colonyId));
            board.colonyId = colonyId;
            board.lastSeenTick = now;
            styleAnchor(level, anchor);
            refreshSlots(level, board, data);
        }

        // boards of this colony whose anchor chunk was scanned but the anchor is gone
        final Iterator<Map.Entry<String, BoardRecord>> it = data.boards.entrySet().iterator();
        while (it.hasNext())
        {
            final BoardRecord b = it.next().getValue();
            if (b.colonyId == colonyId && b.dimension.equals(dim) && !anchorsFound.contains(b.anchor)
                && scannedChunks.contains(new net.minecraft.world.level.ChunkPos(b.anchor).toLong()))
            {
                for (final Map.Entry<BlockPos, SignAssignment> a : b.assignments.entrySet())
                {
                    releaseNeedSign(data, a.getKey(), a.getValue());
                }
                it.remove();
            }
        }
        data.setDirty();
    }

    private static void styleAnchor(final ServerLevel level, final BlockPos anchor)
    {
        if (level.getBlockEntity(anchor) instanceof SignBlockEntity sign && !sign.isWaxed())
        {
            sign.setText(SignTexts.anchor(), true);
            sign.setWaxed(true);
        }
    }

    /** Slots = signs within the slot radius that are blank, or already managed by this board. */
    private static void refreshSlots(final ServerLevel level, final BoardRecord board, final SmartNpcData data)
    {
        final int r = Config.BOARD_SLOT_RADIUS.get();
        final List<BlockPos> found = new ArrayList<>();
        BlockPos lectern = null;
        final List<BlockPos> shelves = new ArrayList<>();
        for (final BlockPos p : BlockPos.betweenClosed(board.anchor.offset(-r, -r, -r), board.anchor.offset(r, r, r)))
        {
            if (p.equals(board.anchor) || !level.isLoaded(p))
            {
                continue;
            }
            if (level.getBlockEntity(p) instanceof LecternBlockEntity
                && (lectern == null || p.distSqr(board.anchor) < lectern.distSqr(board.anchor)))
            {
                lectern = p.immutable();
            }
            if (level.getBlockEntity(p) instanceof ChiseledBookShelfBlockEntity)
            {
                shelves.add(p.immutable());
            }
            if (level.getBlockEntity(p) instanceof SignBlockEntity sign)
            {
                final BlockPos pos = p.immutable();
                if (board.assignments.containsKey(pos) || (isBlank(sign) && !sign.isWaxed()))
                {
                    found.add(pos);
                }
            }
        }
        board.lecternPos = lectern;
        shelves.sort(Comparator.comparingDouble(p -> p.distSqr(board.anchor)));
        board.shelves.clear();
        board.shelves.addAll(shelves);
        found.sort(Comparator.comparingDouble(p -> p.distSqr(board.anchor)));
        board.slots.clear();
        board.slots.addAll(found);

        // forget assignments whose sign was broken
        final Iterator<Map.Entry<BlockPos, SignAssignment>> it = board.assignments.entrySet().iterator();
        while (it.hasNext())
        {
            final Map.Entry<BlockPos, SignAssignment> e = it.next();
            if (!board.slots.contains(e.getKey()))
            {
                releaseNeedSign(data, e.getKey(), e.getValue());
                it.remove();
            }
        }
    }

    private static void releaseNeedSign(final SmartNpcData data, final BlockPos pos, final SignAssignment a)
    {
        if (a.kind() == SignAssignment.Kind.NEED)
        {
            final NeedRecord n = data.needs.get(a.needId());
            if (n != null && pos.equals(n.signPos))
            {
                n.signPos = null;
            }
        }
        else if (a.kind() == SignAssignment.Kind.PETITION)
        {
            final com.kenmunk.smarternpc.data.Grievance g = data.grievances.get(a.needId());
            if (g != null && pos.equals(g.signPos))
            {
                g.signPos = null;
            }
        }
        else if (a.kind() == SignAssignment.Kind.NOTICE)
        {
            final com.kenmunk.smarternpc.data.Citation c = data.citations.get(a.needId());
            if (c != null && pos.equals(c.signPos))
            {
                c.signPos = null;
            }
        }
    }

    // ---- queries ----

    public static List<BoardRecord> boardsOf(final SmartNpcData data, final int colonyId, final String dim)
    {
        final List<BoardRecord> out = new ArrayList<>();
        for (final BoardRecord b : data.boards.values())
        {
            if (b.colonyId == colonyId && b.dimension.equals(dim))
            {
                out.add(b);
            }
        }
        return out;
    }

    @Nullable
    public static BoardRecord nearestBoard(final SmartNpcData data, final int colonyId, final String dim, final BlockPos from)
    {
        return boardsOf(data, colonyId, dim).stream()
            .min(Comparator.comparingDouble(b -> b.anchor.distSqr(from)))
            .orElse(null);
    }

    public static Optional<SignAssignment> assignmentAt(final SmartNpcData data, final String dim, final BlockPos pos)
    {
        for (final BoardRecord b : data.boards.values())
        {
            if (b.dimension.equals(dim))
            {
                final SignAssignment a = b.assignments.get(pos);
                if (a != null)
                {
                    return Optional.of(a);
                }
            }
        }
        return Optional.empty();
    }

    // ---- writing ----

    /**
     * Posts a need on the board, respecting the sign budget: free slot first, then a finished need's sign,
     * then a [Can Make] sign. Needs always win over [Can Make].
     *
     * @return true if the need is now on the board
     */
    public static boolean postNeed(final ServerLevel level, final BoardRecord board, final NeedRecord need, final SmartNpcData data, final long now)
    {
        return postNeed(level, board, need, data, now, null);
    }

    /** As above; a {@code poster} with no free slot puts up a new sign before anything is evicted. */
    public static boolean postNeed(final ServerLevel level, final BoardRecord board, final NeedRecord need, final SmartNpcData data, final long now,
        @Nullable final com.minecolonies.api.colony.ICitizenData poster)
    {
        if (need.signPos != null)
        {
            return true;
        }
        final long openFromBuilding = data.needs.values().stream()
            .filter(n -> n.isActive() && n.signPos != null && n.requesterBuilding.equals(need.requesterBuilding))
            .count();
        if (openFromBuilding >= Config.MAX_NEED_SIGNS_PER_BUILDING.get())
        {
            return false;
        }
        BlockPos slot = freeOrPlaced(level, board, data, poster);
        if (slot == null)
        {
            slot = evictable(board, data, true);
        }
        if (slot == null)
        {
            return false;
        }
        final SignAssignment old = board.assignments.get(slot);
        if (old != null)
        {
            releaseNeedSign(data, slot, old);
        }
        board.assignments.put(slot, SignAssignment.need(need.colonyId, need.id));
        need.signPos = slot;
        writeSign(level, slot, SignTexts.need(need, now), true);
        data.setDirty();
        return true;
    }

    /**
     * Shows a crafting building's [Can Make] summary: at most one per building, and all [Can Make] signs
     * together at most {@code canMakeBoardShare} of the board. Only free slots are used.
     */
    public static boolean postCanMake(final ServerLevel level, final BoardRecord board, final int colonyId, final BlockPos building,
        final SignText text, final SmartNpcData data)
    {
        return postCanMake(level, board, colonyId, building, text, data, null);
    }

    public static boolean postCanMake(final ServerLevel level, final BoardRecord board, final int colonyId, final BlockPos building,
        final SignText text, final SmartNpcData data, @Nullable final com.minecolonies.api.colony.ICitizenData poster)
    {
        for (final Map.Entry<BlockPos, SignAssignment> e : board.assignments.entrySet())
        {
            if (e.getValue().kind() == SignAssignment.Kind.CAN_MAKE && e.getValue().building().equals(building))
            {
                writeSign(level, e.getKey(), text, true);
                return true;
            }
        }
        final int maxCanMake = (int) Math.floor(board.slots.size() * Config.CAN_MAKE_BOARD_SHARE.get());
        if (board.countAssigned(SignAssignment.Kind.CAN_MAKE) >= maxCanMake)
        {
            return false;
        }
        final BlockPos slot = freeOrPlaced(level, board, data, poster);
        if (slot == null)
        {
            return false;
        }
        board.assignments.put(slot, SignAssignment.canMake(colonyId, building));
        writeSign(level, slot, text, true);
        data.setDirty();
        return true;
    }

    /**
     * Posts (or updates) a guard's [Notice] for a citation. Uses a free slot, or one holding a finished need.
     *
     * @return false if the board has no room
     */
    public static boolean postNotice(final ServerLevel level, final BoardRecord board, final com.kenmunk.smarternpc.data.Citation c,
        final SignText text, final SmartNpcData data)
    {
        return postNotice(level, board, c, text, data, null);
    }

    public static boolean postNotice(final ServerLevel level, final BoardRecord board, final com.kenmunk.smarternpc.data.Citation c,
        final SignText text, final SmartNpcData data, @Nullable final com.minecolonies.api.colony.ICitizenData poster)
    {
        if (c.signPos != null && board.assignments.containsKey(c.signPos))
        {
            writeSign(level, c.signPos, text, true);
            return true;
        }
        BlockPos slot = freeOrPlaced(level, board, data, poster);
        if (slot == null)
        {
            slot = evictable(board, data, false);
            if (slot == null)
            {
                return false;
            }
            releaseNeedSign(data, slot, board.assignments.remove(slot));
        }
        board.assignments.put(slot, SignAssignment.notice(c.colonyId, c.id, c.building));
        c.signPos = slot;
        writeSign(level, slot, text, true);
        data.setDirty();
        return true;
    }

    /** Posts (or updates) a grievance's [Petition]. Uses a free slot, or one holding a finished need. */
    public static boolean postPetition(final ServerLevel level, final BoardRecord board, final com.kenmunk.smarternpc.data.Grievance g,
        final SignText text, final SmartNpcData data)
    {
        return postPetition(level, board, g, text, data, null);
    }

    public static boolean postPetition(final ServerLevel level, final BoardRecord board, final com.kenmunk.smarternpc.data.Grievance g,
        final SignText text, final SmartNpcData data, @Nullable final com.minecolonies.api.colony.ICitizenData poster)
    {
        if (g.signPos != null && board.assignments.containsKey(g.signPos))
        {
            writeSign(level, g.signPos, text, true);
            return true;
        }
        BlockPos slot = freeOrPlaced(level, board, data, poster);
        if (slot == null)
        {
            slot = evictable(board, data, true);
            if (slot == null)
            {
                return false;
            }
            releaseNeedSign(data, slot, board.assignments.remove(slot));
        }
        board.assignments.put(slot, SignAssignment.petition(g.colonyId, g.id));
        g.signPos = slot;
        writeSign(level, slot, text, true);
        data.setDirty();
        return true;
    }

    /**
     * Posts or updates a [Hiring], [Seeking] or [Crew] sign (Features 2–3): its existing slot if it has one, else a free
     * slot, else a new sign the poster puts up, else a finished need's or a [Can Make] sign.
     *
     * @return the sign's position, or null if the board has no room
     */
    @Nullable
    public static BlockPos post(final ServerLevel level, final BoardRecord board, final SignAssignment a, final SignText text, final SmartNpcData data,
        @Nullable final com.minecolonies.api.colony.ICitizenData poster)
    {
        for (final Map.Entry<BlockPos, SignAssignment> e : board.assignments.entrySet())
        {
            if (e.getValue().equals(a))
            {
                writeSign(level, e.getKey(), text, true);
                return e.getKey();
            }
        }
        BlockPos slot = freeOrPlaced(level, board, data, poster);
        if (slot == null)
        {
            slot = evictable(board, data, true);
            if (slot == null)
            {
                return null;
            }
            releaseNeedSign(data, slot, board.assignments.remove(slot));
        }
        board.assignments.put(slot, a);
        writeSign(level, slot, text, true);
        data.setDirty();
        return slot;
    }

    /** Where a sign is posted (any board), or null. */
    @Nullable
    public static BlockPos find(final SmartNpcData data, final SignAssignment a)
    {
        for (final BoardRecord b : data.boards.values())
        {
            for (final Map.Entry<BlockPos, SignAssignment> e : b.assignments.entrySet())
            {
                if (e.getValue().equals(a))
                {
                    return e.getKey();
                }
            }
        }
        return null;
    }

    /** Every posted sign of a kind in a colony: position → assignment. */
    public static Map<BlockPos, SignAssignment> all(final SmartNpcData data, final int colonyId, final SignAssignment.Kind kind)
    {
        final Map<BlockPos, SignAssignment> out = new java.util.LinkedHashMap<>();
        for (final BoardRecord b : data.boards.values())
        {
            for (final Map.Entry<BlockPos, SignAssignment> e : b.assignments.entrySet())
            {
                if (e.getValue().kind() == kind && e.getValue().colonyId() == colonyId)
                {
                    out.put(e.getKey(), e.getValue());
                }
            }
        }
        return out;
    }

    /** Rewrites a posted sign's text. */
    public static void rewrite(final ServerLevel level, final BlockPos pos, final SignText text)
    {
        if (level.isLoaded(pos))
        {
            writeSign(level, pos, text, true);
        }
    }

    /** A free slot, or a new sign the poster puts up (when it has a sign item and the board has room). */
    @Nullable
    private static BlockPos freeOrPlaced(final ServerLevel level, final BoardRecord board, final SmartNpcData data,
        @Nullable final com.minecolonies.api.colony.ICitizenData poster)
    {
        final BlockPos free = firstFreeSlot(board);
        if (free != null || poster == null)
        {
            return free;
        }
        return SignPlacer.place(level, board, poster, data);
    }

    /** Rewrites a need's sign after its state changed. */
    public static void refreshNeedSign(final ServerLevel level, final NeedRecord need, final long now)
    {
        if (need.signPos != null && level.isLoaded(need.signPos))
        {
            writeSign(level, need.signPos, SignTexts.need(need, now), true);
        }
    }

    /** Blanks a sign and frees its slot. */
    public static void clearSlot(final ServerLevel level, final SmartNpcData data, final BlockPos pos)
    {
        for (final BoardRecord b : data.boards.values())
        {
            final SignAssignment a = b.assignments.remove(pos);
            if (a != null)
            {
                releaseNeedSign(data, pos, a);
            }
        }
        if (level.isLoaded(pos))
        {
            writeSign(level, pos, SignTexts.blank(), false);
        }
        data.setDirty();
    }

    @Nullable
    private static BlockPos firstFreeSlot(final BoardRecord board)
    {
        for (final BlockPos p : board.slots)
        {
            if (!board.assignments.containsKey(p))
            {
                return p;
            }
        }
        return null;
    }

    /** Finished needs first (oldest), then [Can Make] signs if {@code allowCanMake}. */
    @Nullable
    private static BlockPos evictable(final BoardRecord board, final SmartNpcData data, final boolean allowCanMake)
    {
        BlockPos best = null;
        long bestTick = Long.MAX_VALUE;
        for (final Map.Entry<BlockPos, SignAssignment> e : board.assignments.entrySet())
        {
            if (e.getValue().kind() == SignAssignment.Kind.NEED)
            {
                final NeedRecord n = data.needs.get(e.getValue().needId());
                if (n == null || !n.isActive())
                {
                    final long t = n == null ? Long.MIN_VALUE : n.stateTick;
                    if (t < bestTick)
                    {
                        best = e.getKey();
                        bestTick = t;
                    }
                }
            }
        }
        if (best != null || !allowCanMake)
        {
            return best;
        }
        for (final Map.Entry<BlockPos, SignAssignment> e : board.assignments.entrySet())
        {
            if (e.getValue().kind() == SignAssignment.Kind.CAN_MAKE)
            {
                return e.getKey();
            }
        }
        return null;
    }

    private static void writeSign(final ServerLevel level, final BlockPos pos, final SignText text, final boolean waxed)
    {
        if (level.getBlockEntity(pos) instanceof SignBlockEntity sign)
        {
            sign.setText(text, true);
            sign.setWaxed(waxed);
        }
    }

    // ---- reading ----

    public static String line(final SignText text, final int i)
    {
        return text.getMessage(i, false).getString();
    }

    public static boolean isBlank(final SignBlockEntity sign)
    {
        for (int i = 0; i < 4; i++)
        {
            if (!line(sign.getFrontText(), i).isBlank())
            {
                return false;
            }
        }
        return true;
    }
}
