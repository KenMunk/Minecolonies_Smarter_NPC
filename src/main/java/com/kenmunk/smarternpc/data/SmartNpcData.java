package com.kenmunk.smarternpc.data;

import com.kenmunk.smarternpc.brain.Brain;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything the mod saves, stored once per world (in the overworld's data folder as smarternpc.dat):
 * the brain, needs, decisions, per-citizen learned recipes, boards, and the daily learning counter.
 */
public final class SmartNpcData extends SavedData
{
    private static final String NAME = "smarternpc";

    public Brain brain = Brain.fresh();
    public int nextNeedId = 1;
    public final Map<Integer, NeedRecord> needs = new LinkedHashMap<>();
    public int nextNoteId = 1;
    public final Map<Integer, NoteRecord> notes = new LinkedHashMap<>();
    public final Map<Long, DecisionRecord> decisions = new LinkedHashMap<>();
    /** key "colonyId:citizenId" */
    public final Map<String, List<LearnedRecipe>> learned = new LinkedHashMap<>();
    /** key "dimension|x,y,z" */
    public final Map<String, BoardRecord> boards = new LinkedHashMap<>();
    /** colonyId -> {day, learnedThatDay} */
    public final Map<Integer, long[]> learnCounter = new LinkedHashMap<>();

    public static SmartNpcData get(final MinecraftServer server)
    {
        return server.overworld().getDataStorage().computeIfAbsent(
            new SavedData.Factory<>(SmartNpcData::new, SmartNpcData::load), NAME);
    }

    public static String citizenKey(final int colonyId, final int citizenId)
    {
        return colonyId + ":" + citizenId;
    }

    public static String boardKey(final String dimension, final BlockPos anchor)
    {
        return dimension + "|" + anchor.getX() + "," + anchor.getY() + "," + anchor.getZ();
    }

    public List<LearnedRecipe> learnedBy(final int colonyId, final int citizenId)
    {
        return learned.computeIfAbsent(citizenKey(colonyId, citizenId), k -> new ArrayList<>());
    }

    /** @return true if the colony may learn another recipe today, counting it if so */
    public boolean tryConsumeLearnBudget(final int colonyId, final long day, final int maxPerDay)
    {
        final long[] c = learnCounter.computeIfAbsent(colonyId, k -> new long[] {day, 0});
        if (c[0] != day)
        {
            c[0] = day;
            c[1] = 0;
        }
        if (c[1] >= maxPerDay)
        {
            return false;
        }
        c[1]++;
        setDirty();
        return true;
    }

    @Override
    public CompoundTag save(final CompoundTag tag, final HolderLookup.Provider registries)
    {
        tag.putByteArray("brain", brain.toBytes());
        tag.putInt("nextNeed", nextNeedId);

        final ListTag needList = new ListTag();
        needs.values().forEach(n -> needList.add(n.save()));
        tag.put("needs", needList);

        tag.putInt("nextNote", nextNoteId);
        final ListTag noteList = new ListTag();
        notes.values().forEach(n -> noteList.add(n.save()));
        tag.put("notes", noteList);

        final ListTag decisionList = new ListTag();
        decisions.values().forEach(d -> decisionList.add(d.save()));
        tag.put("decisions", decisionList);

        final CompoundTag learnedTag = new CompoundTag();
        learned.forEach((k, list) -> {
            final ListTag l = new ListTag();
            list.forEach(r -> l.add(r.save()));
            learnedTag.put(k, l);
        });
        tag.put("learned", learnedTag);

        final ListTag boardList = new ListTag();
        boards.values().forEach(b -> boardList.add(b.save()));
        tag.put("boards", boardList);

        final CompoundTag counter = new CompoundTag();
        learnCounter.forEach((colony, c) -> counter.putLongArray(String.valueOf(colony), c));
        tag.put("learnCounter", counter);
        return tag;
    }

    private static SmartNpcData load(final CompoundTag tag, final HolderLookup.Provider registries)
    {
        final SmartNpcData d = new SmartNpcData();
        d.brain = Brain.fromBytes(tag.getByteArray("brain"));
        d.nextNeedId = Math.max(1, tag.getInt("nextNeed"));
        for (final Tag t : tag.getList("needs", Tag.TAG_COMPOUND))
        {
            final NeedRecord n = NeedRecord.load((CompoundTag) t);
            d.needs.put(n.id, n);
        }
        d.nextNoteId = Math.max(1, tag.getInt("nextNote"));
        for (final Tag t : tag.getList("notes", Tag.TAG_COMPOUND))
        {
            final NoteRecord n = NoteRecord.load((CompoundTag) t);
            d.notes.put(n.id, n);
        }
        for (final Tag t : tag.getList("decisions", Tag.TAG_COMPOUND))
        {
            final DecisionRecord r = DecisionRecord.load((CompoundTag) t);
            d.decisions.put(r.id, r);
        }
        final CompoundTag learnedTag = tag.getCompound("learned");
        for (final String key : learnedTag.getAllKeys())
        {
            final List<LearnedRecipe> list = new ArrayList<>();
            for (final Tag t : learnedTag.getList(key, Tag.TAG_COMPOUND))
            {
                list.add(LearnedRecipe.load((CompoundTag) t));
            }
            d.learned.put(key, list);
        }
        for (final Tag t : tag.getList("boards", Tag.TAG_COMPOUND))
        {
            final BoardRecord b = BoardRecord.load((CompoundTag) t);
            d.boards.put(boardKey(b.dimension, b.anchor), b);
        }
        final CompoundTag counter = tag.getCompound("learnCounter");
        for (final String key : counter.getAllKeys())
        {
            try
            {
                d.learnCounter.put(Integer.parseInt(key), counter.getLongArray(key));
            }
            catch (final NumberFormatException ignored)
            {
                // skip a corrupt entry
            }
        }
        return d;
    }
}
