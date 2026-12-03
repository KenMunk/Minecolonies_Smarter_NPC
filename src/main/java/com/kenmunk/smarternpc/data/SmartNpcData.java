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
    /** The second network: mass-demand decisions (wait, petition, protest). */
    public Brain grievanceBrain = Brain.fresh(Brain.GRIEVANCE);
    /** Incremented every time the server (world) starts: "sessions" for grievances. */
    public int session;
    public int nextGrievanceId = 1;
    public final Map<Integer, Grievance> grievances = new LinkedHashMap<>();
    /** colonyId -> {protests held, protests whose need was then met} */
    public final Map<Integer, int[]> protestRecord = new LinkedHashMap<>();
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
    /** citizenKey -> how appreciated the citizen feels */
    public final Map<String, Goodwill> goodwill = new LinkedHashMap<>();
    /** "journal:colony:citizen" or "colony:colonyId" -> volumes started so far */
    public final Map<String, Integer> volumes = new LinkedHashMap<>();
    /** "colony|building|recipe" -> {last used tick (-1 = never), times used, first seen tick} */
    public final Map<String, long[]> recipeUse = new LinkedHashMap<>();
    public int nextCitationId = 1;
    public final Map<Integer, Citation> citations = new LinkedHashMap<>();
    /** Citation keys (hut + recipe) the player licensed: guards leave them alone. */
    public final java.util.Set<String> licenses = new java.util.LinkedHashSet<>();

    // ---- Feature 2: callings and apprenticeship ----
    /** The shared career brain: what citizens do about their (personal) preferences. */
    public Brain careerBrain = Brain.fresh(Brain.CAREER);
    /** citizenKey → career record (makeup, personal network, role, discontent) */
    public final Map<String, CareerRecord> careers = new LinkedHashMap<>();
    public Relationships relationships = new Relationships();

    // ---- Feature 3: builder crews ----
    public Brain crewBrain = Brain.fresh(Brain.CREW);
    public CrewData crews = new CrewData();

    // ---- Feature 4: militia ----
    public Brain musterBrain = Brain.fresh(Brain.MUSTER);
    public MilitiaData militia = new MilitiaData();

    public CareerRecord career(final int colonyId, final int citizenId)
    {
        return careers.computeIfAbsent(citizenKey(colonyId, citizenId), k -> new CareerRecord(colonyId, citizenId));
    }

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

    public Goodwill goodwillOf(final int colonyId, final int citizenId)
    {
        return goodwill.computeIfAbsent(citizenKey(colonyId, citizenId), k -> new Goodwill());
    }

    /** Starts a new volume and returns its number (1 for the first). */
    public int nextVolume(final String key)
    {
        setDirty();
        return volumes.merge(key, 1, Integer::sum);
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
        tag.putByteArray("grievanceBrain", grievanceBrain.toBytes());
        tag.putInt("session", session);
        tag.putInt("nextGrievance", nextGrievanceId);
        final ListTag grievanceList = new ListTag();
        grievances.values().forEach(g -> grievanceList.add(g.save()));
        tag.put("grievances", grievanceList);
        final CompoundTag pr = new CompoundTag();
        protestRecord.forEach((k, v) -> pr.putIntArray(String.valueOf(k), v));
        tag.put("protestRecord", pr);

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

        final CompoundTag gw = new CompoundTag();
        goodwill.forEach((k, g) -> gw.put(k, g.save()));
        tag.put("goodwill", gw);
        final CompoundTag vol = new CompoundTag();
        volumes.forEach(vol::putInt);
        tag.put("volumes", vol);
        final CompoundTag use = new CompoundTag();
        recipeUse.forEach(use::putLongArray);
        tag.put("recipeUse", use);
        tag.putInt("nextCitation", nextCitationId);
        final ListTag citationList = new ListTag();
        citations.values().forEach(c -> citationList.add(c.save()));
        tag.put("citations", citationList);
        final ListTag licenseList = new ListTag();
        licenses.forEach(l -> licenseList.add(net.minecraft.nbt.StringTag.valueOf(l)));
        tag.put("licenses", licenseList);

        tag.putByteArray("careerBrain", careerBrain.toBytes());
        final ListTag careerList = new ListTag();
        careers.values().forEach(r -> careerList.add(r.save()));
        tag.put("careers", careerList);
        tag.put("relationships", relationships.save());
        tag.putByteArray("crewBrain", crewBrain.toBytes());
        tag.put("crews", crews.save());
        tag.putByteArray("musterBrain", musterBrain.toBytes());
        tag.put("militia", militia.save());
        return tag;
    }

    private static SmartNpcData load(final CompoundTag tag, final HolderLookup.Provider registries)
    {
        final SmartNpcData d = new SmartNpcData();
        d.brain = Brain.fromBytes(tag.getByteArray("brain"));
        d.nextNeedId = Math.max(1, tag.getInt("nextNeed"));
        d.grievanceBrain = Brain.fromBytes(tag.getByteArray("grievanceBrain"), Brain.GRIEVANCE);
        d.session = tag.getInt("session");
        d.nextGrievanceId = Math.max(1, tag.getInt("nextGrievance"));
        for (final Tag t : tag.getList("grievances", Tag.TAG_COMPOUND))
        {
            final Grievance g = Grievance.load((CompoundTag) t);
            d.grievances.put(g.id, g);
        }
        final CompoundTag pr = tag.getCompound("protestRecord");
        for (final String key : pr.getAllKeys())
        {
            try
            {
                d.protestRecord.put(Integer.parseInt(key), pr.getIntArray(key));
            }
            catch (final NumberFormatException ignored)
            {
                // skip
            }
        }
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
        final CompoundTag gw = tag.getCompound("goodwill");
        for (final String key : gw.getAllKeys())
        {
            d.goodwill.put(key, Goodwill.load(gw.getCompound(key)));
        }
        final CompoundTag use = tag.getCompound("recipeUse");
        for (final String key : use.getAllKeys())
        {
            final long[] u = use.getLongArray(key);
            if (u.length == 3)
            {
                d.recipeUse.put(key, u);
            }
        }
        d.nextCitationId = Math.max(1, tag.getInt("nextCitation"));
        for (final Tag t : tag.getList("citations", Tag.TAG_COMPOUND))
        {
            final Citation c = Citation.load((CompoundTag) t);
            d.citations.put(c.id, c);
        }
        final ListTag licenseList = tag.getList("licenses", Tag.TAG_STRING);
        for (int i = 0; i < licenseList.size(); i++)
        {
            d.licenses.add(licenseList.getString(i));
        }
        final CompoundTag vol = tag.getCompound("volumes");
        for (final String key : vol.getAllKeys())
        {
            d.volumes.put(key, vol.getInt(key));
        }

        d.careerBrain = Brain.fromBytes(tag.getByteArray("careerBrain"), Brain.CAREER);
        for (final Tag t : tag.getList("careers", Tag.TAG_COMPOUND))
        {
            final CareerRecord r = CareerRecord.load((CompoundTag) t);
            d.careers.put(r.key(), r);
        }
        d.relationships = Relationships.load(tag.getCompound("relationships"));
        d.crewBrain = Brain.fromBytes(tag.getByteArray("crewBrain"), Brain.CREW);
        d.crews = CrewData.load(tag.getCompound("crews"));
        d.musterBrain = Brain.fromBytes(tag.getByteArray("musterBrain"), Brain.MUSTER);
        d.militia = MilitiaData.load(tag.getCompound("militia"));
        return d;
    }
}
