package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.data.SmartNpcData;
import net.minecraft.core.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * What each citizen knows, learned only through in-world channels: reading board signs or hearing chat.
 * Kept in memory only; after a restart citizens re-learn by passing the board again.
 */
public final class Knowledge
{
    /** citizenKey -> need ids the citizen has heard of or read */
    private final Map<String, Set<Integer>> knownNeeds = new HashMap<>();
    /** citizenKey -> crafting building -> tick its [Can Make] sign was studied (full recipe list known) */
    private final Map<String, Map<BlockPos, Long>> studiedCanMake = new HashMap<>();
    /** citizenKey -> crafting building -> tick it was seen FULL on a [Can Make] sign */
    private final Map<String, Map<BlockPos, Long>> seenFull = new HashMap<>();
    /** "needId|citizenKey" pairs that already made (or had no) decision */
    private final Set<String> considered = new HashSet<>();
    /** citizenKey -> note ids the citizen has read, heard, or written */
    private final Map<String, Set<Integer>> knownNotes = new HashMap<>();

    /** @return true if this was news to the citizen */
    public boolean learnNote(final int colonyId, final int citizenId, final int noteId)
    {
        return knownNotes.computeIfAbsent(SmartNpcData.citizenKey(colonyId, citizenId), k -> new HashSet<>()).add(noteId);
    }

    public Set<Integer> notesOf(final int colonyId, final int citizenId)
    {
        return knownNotes.getOrDefault(SmartNpcData.citizenKey(colonyId, citizenId), Set.of());
    }

    public boolean learnNeed(final int colonyId, final int citizenId, final int needId)
    {
        return knownNeeds.computeIfAbsent(SmartNpcData.citizenKey(colonyId, citizenId), k -> new HashSet<>()).add(needId);
    }

    public boolean knowsNeed(final int colonyId, final int citizenId, final int needId)
    {
        final Set<Integer> s = knownNeeds.get(SmartNpcData.citizenKey(colonyId, citizenId));
        return s != null && s.contains(needId);
    }

    public void studied(final int colonyId, final int citizenId, final BlockPos building, final long tick)
    {
        studiedCanMake.computeIfAbsent(SmartNpcData.citizenKey(colonyId, citizenId), k -> new HashMap<>()).put(building, tick);
    }

    public Map<BlockPos, Long> studiedBy(final int colonyId, final int citizenId)
    {
        return studiedCanMake.getOrDefault(SmartNpcData.citizenKey(colonyId, citizenId), Map.of());
    }

    public void sawFull(final int colonyId, final int citizenId, final BlockPos building, final boolean full, final long tick)
    {
        final Map<BlockPos, Long> m = seenFull.computeIfAbsent(SmartNpcData.citizenKey(colonyId, citizenId), k -> new HashMap<>());
        if (full)
        {
            m.put(building, tick);
        }
        else
        {
            m.remove(building);
        }
    }

    public boolean believesFull(final int colonyId, final int citizenId, final BlockPos building)
    {
        final Map<BlockPos, Long> m = seenFull.get(SmartNpcData.citizenKey(colonyId, citizenId));
        return m != null && m.containsKey(building);
    }

    /** @return true the first time this citizen considers this need */
    public boolean markConsidered(final int needId, final int colonyId, final int citizenId)
    {
        return considered.add(needId + "|" + SmartNpcData.citizenKey(colonyId, citizenId));
    }

    public int knownNeedCount(final int colonyId, final int citizenId)
    {
        final Set<Integer> s = knownNeeds.get(SmartNpcData.citizenKey(colonyId, citizenId));
        return s == null ? 0 : s.size();
    }

    public void forgetNeed(final int needId)
    {
        knownNeeds.values().forEach(s -> s.remove(needId));
        considered.removeIf(k -> k.startsWith(needId + "|"));
    }

    public void clear()
    {
        knownNeeds.clear();
        studiedCanMake.clear();
        seenFull.clear();
        considered.clear();
        knownNotes.clear();
    }
}
