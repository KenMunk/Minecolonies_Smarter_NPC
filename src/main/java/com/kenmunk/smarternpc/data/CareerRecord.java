package com.kenmunk.smarternpc.data;

import com.kenmunk.smarternpc.brain.Calling;
import com.kenmunk.smarternpc.brain.Makeup;
import com.kenmunk.smarternpc.brain.PreferenceNet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

/**
 * One citizen's career state (Feature 2): its innate makeup, its personal preference network, what it does now, and
 * what it has felt doing it.
 */
public final class CareerRecord
{
    public enum Role
    {
        CHILD, JOBLESS, APPRENTICE, WORKER
    }

    public final int colonyId;
    public final int citizenId;
    public UUID uuid;
    public Makeup makeup;

    /** Saved bytes of the personal network; {@link #net} is the live one (built lazily). */
    public byte[] netBlob = new byte[0];
    public transient PreferenceNet net;

    public Role role = Role.JOBLESS;
    public long roleSinceDay;
    /** Job id path at the last dawn ("" when jobless). */
    public String job = "";
    public int masterId = -1;
    public long apprenticeSinceDay;
    public int switches;

    /** Stored preferences per calling (the network's ratings), and how many days of experience back each. */
    public final double[] prefs = new double[Calling.COUNT];
    public final int[] daysAt = new int[Calling.COUNT];
    public final double[] recentAt = new double[Calling.COUNT];
    public final double[] levelsAt = new double[Calling.COUNT];
    public final double[] thanksAt = new double[Calling.COUNT];
    public final double[] idleAt = new double[Calling.COUNT];
    /** The last 7 days' felt satisfaction. */
    public final Deque<Double> week = new ArrayDeque<>();
    /** Sum of skill levels at the last dawn, to count levels gained. */
    public int skillSumAtDawn = -1;
    public long lastDawnDay = -1;

    // today's tallies (reset at dawn)
    public int practiceTicks;
    public int practiceTicksWithMaster;
    public int crewTicks;
    public int idleTicksSeen;
    public int workTicksSeen;
    public int thanksToday;

    // discontent
    public int discontentDays;
    /** 0 content, 1 grumbling, 2 asked the player, 3 seeking (posted), 4 gave notice. */
    public int stage;
    public long promiseUntil;
    public boolean promiseBroken;
    public long encouragedUntil;

    // notice and the price to stay
    public long noticeUntil;
    public String noticeItem = "";
    public int noticeCount;
    public int noticeTier;
    public long retainedUntil;
    public long retainedSince;
    public int timesRetained;

    /** Open career-brain decision (-1 none) and what it chose. */
    public long openDecision = -1;
    public String openOption = "";
    public long lastReviewDay = -1;
    public long lastRejoinTick;
    /** The decision that started the current apprenticeship (credited when it ends in a hire). */
    public long apprenticeDecision = -1;
    /** The decision that put the citizen in its current job, and when (a player override within the window counts against it). */
    public long placedDecision = -1;
    public long placedTick;

    public CareerRecord(final int colonyId, final int citizenId)
    {
        this.colonyId = colonyId;
        this.citizenId = citizenId;
    }

    public String key()
    {
        return SmartNpcData.citizenKey(colonyId, citizenId);
    }

    public double meanWeek()
    {
        if (week.isEmpty())
        {
            return 0.5;
        }
        double s = 0;
        for (final double d : week)
        {
            s += d;
        }
        return s / week.size();
    }

    /** Last 3 days minus the week's mean. */
    public double trend()
    {
        if (week.size() < 4)
        {
            return 0;
        }
        final Double[] arr = week.toArray(new Double[0]);
        double last = 0;
        for (int i = arr.length - 3; i < arr.length; i++)
        {
            last += arr[i];
        }
        return last / 3 - meanWeek();
    }

    public Calling calling()
    {
        int best = 0;
        for (int i = 1; i < prefs.length; i++)
        {
            if (prefs[i] > prefs[best])
            {
                best = i;
            }
        }
        return Calling.values()[best];
    }

    public double retentionBonus(final long now)
    {
        if (now >= retainedUntil || retainedUntil <= retainedSince)
        {
            return 0;
        }
        return Math.max(0, Math.min(1, (double) (retainedUntil - now) / (retainedUntil - retainedSince)));
    }

    public CompoundTag save()
    {
        final CompoundTag t = new CompoundTag();
        t.putInt("colony", colonyId);
        t.putInt("citizen", citizenId);
        if (uuid != null)
        {
            t.putUUID("uuid", uuid);
        }
        if (makeup != null)
        {
            t.put("enjoy", doubles(makeup.enjoyments()));
            t.putDouble("mood", makeup.baselineMood());
        }
        if (net != null)
        {
            netBlob = net.toBytes();
        }
        t.putByteArray("net", netBlob);
        t.putString("role", role.name());
        t.putLong("roleSince", roleSinceDay);
        t.putString("job", job);
        t.putInt("master", masterId);
        t.putLong("apprSince", apprenticeSinceDay);
        t.putInt("switches", switches);
        t.put("prefs", doubles(prefs));
        t.putIntArray("daysAt", daysAt);
        t.put("recentAt", doubles(recentAt));
        t.put("levelsAt", doubles(levelsAt));
        t.put("thanksAt", doubles(thanksAt));
        t.put("idleAt", doubles(idleAt));
        t.put("week", doubles(week.stream().mapToDouble(Double::doubleValue).toArray()));
        t.putInt("skillSum", skillSumAtDawn);
        t.putLong("dawn", lastDawnDay);
        t.putInt("discDays", discontentDays);
        t.putInt("stage", stage);
        t.putLong("promise", promiseUntil);
        t.putBoolean("broken", promiseBroken);
        t.putLong("encouraged", encouragedUntil);
        t.putLong("notice", noticeUntil);
        t.putString("noticeItem", noticeItem);
        t.putInt("noticeCount", noticeCount);
        t.putInt("noticeTier", noticeTier);
        t.putLong("retained", retainedUntil);
        t.putLong("retainedSince", retainedSince);
        t.putInt("timesRetained", timesRetained);
        t.putLong("decision", openDecision);
        t.putString("option", openOption);
        t.putLong("review", lastReviewDay);
        t.putLong("apprDecision", apprenticeDecision);
        t.putLong("placedDecision", placedDecision);
        t.putLong("placedTick", placedTick);
        return t;
    }

    public static CareerRecord load(final CompoundTag t)
    {
        final CareerRecord r = new CareerRecord(t.getInt("colony"), t.getInt("citizen"));
        if (t.hasUUID("uuid"))
        {
            r.uuid = t.getUUID("uuid");
        }
        final double[] e = readDoubles(t.getList("enjoy", Tag.TAG_DOUBLE));
        if (e.length == Calling.COUNT)
        {
            r.makeup = new Makeup(e, t.getDouble("mood"));
        }
        r.netBlob = t.getByteArray("net");
        try
        {
            r.role = Role.valueOf(t.getString("role"));
        }
        catch (final IllegalArgumentException ex)
        {
            r.role = Role.JOBLESS;
        }
        r.roleSinceDay = t.getLong("roleSince");
        r.job = t.getString("job");
        r.masterId = t.getInt("master");
        r.apprenticeSinceDay = t.getLong("apprSince");
        r.switches = t.getInt("switches");
        copy(readDoubles(t.getList("prefs", Tag.TAG_DOUBLE)), r.prefs);
        final int[] d = t.getIntArray("daysAt");
        System.arraycopy(d, 0, r.daysAt, 0, Math.min(d.length, r.daysAt.length));
        copy(readDoubles(t.getList("recentAt", Tag.TAG_DOUBLE)), r.recentAt);
        copy(readDoubles(t.getList("levelsAt", Tag.TAG_DOUBLE)), r.levelsAt);
        copy(readDoubles(t.getList("thanksAt", Tag.TAG_DOUBLE)), r.thanksAt);
        copy(readDoubles(t.getList("idleAt", Tag.TAG_DOUBLE)), r.idleAt);
        for (final double w : readDoubles(t.getList("week", Tag.TAG_DOUBLE)))
        {
            r.week.addLast(w);
        }
        r.skillSumAtDawn = t.getInt("skillSum");
        r.lastDawnDay = t.getLong("dawn");
        r.discontentDays = t.getInt("discDays");
        r.stage = t.getInt("stage");
        r.promiseUntil = t.getLong("promise");
        r.promiseBroken = t.getBoolean("broken");
        r.encouragedUntil = t.getLong("encouraged");
        r.noticeUntil = t.getLong("notice");
        r.noticeItem = t.getString("noticeItem");
        r.noticeCount = t.getInt("noticeCount");
        r.noticeTier = t.getInt("noticeTier");
        r.retainedUntil = t.getLong("retained");
        r.retainedSince = t.getLong("retainedSince");
        r.timesRetained = t.getInt("timesRetained");
        r.openDecision = t.contains("decision") ? t.getLong("decision") : -1;
        r.openOption = t.getString("option");
        r.lastReviewDay = t.contains("review") ? t.getLong("review") : -1;
        r.apprenticeDecision = t.contains("apprDecision") ? t.getLong("apprDecision") : -1;
        r.placedDecision = t.contains("placedDecision") ? t.getLong("placedDecision") : -1;
        r.placedTick = t.getLong("placedTick");
        return r;
    }

    static ListTag doubles(final double[] values)
    {
        final ListTag l = new ListTag();
        for (final double v : values)
        {
            l.add(DoubleTag.valueOf(v));
        }
        return l;
    }

    static double[] readDoubles(final ListTag l)
    {
        final double[] out = new double[l.size()];
        for (int i = 0; i < out.length; i++)
        {
            out[i] = l.getDouble(i);
        }
        return out;
    }

    private static void copy(final double[] from, final double[] to)
    {
        System.arraycopy(from, 0, to, 0, Math.min(from.length, to.length));
    }
}
