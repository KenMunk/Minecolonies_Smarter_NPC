package com.kenmunk.smarternpc.brain;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The nine callings: groups of MineColonies jobs a citizen can love (Feature 2). Jobs map to callings through
 * {@link #ofJob}, which a datapack can override ({@code data/<ns>/callings/*.json}); unlisted jobs (addons) fall back
 * by their primary skill.
 */
public enum Calling
{
    FIELDS("Fields"),
    HERDS("Herds"),
    WILDS("Wilds"),
    STONE("Stone & Ore"),
    WORKSHOP("Workshop"),
    KITCHEN("Kitchen"),
    LORE("Lore"),
    GUARD("Guard"),
    BUILDING("Building & Hauling");

    public static final int COUNT = values().length;

    private static final Map<String, Calling> DEFAULT_JOBS = new HashMap<>();
    private static final Map<String, Calling> DEFAULT_SKILLS = new HashMap<>();
    private static volatile Map<String, Calling> jobs = DEFAULT_JOBS;
    private static volatile Map<String, Calling> skills = DEFAULT_SKILLS;

    static
    {
        put(FIELDS, "farmer", "planter", "florist", "beekeeper", "composter");
        put(HERDS, "cowboy", "shepherd", "swineherder", "chickenherder", "rabbitherder");
        put(WILDS, "lumberjack", "fisherman", "netherworker");
        put(STONE, "miner", "quarrier", "crusher", "sifter", "smelter", "stonesmeltery", "concretemixer");
        put(WORKSHOP, "sawmill", "stonemason", "blacksmith", "fletcher", "mechanic", "glassblower", "dyer");
        put(KITCHEN, "cook", "cookassistant", "chef", "baker");
        put(LORE, "researcher", "teacher", "enchanter", "alchemist", "healer", "undertaker");
        put(GUARD, "knight", "ranger", "druid", "combattraining", "archertraining");
        put(BUILDING, "builder", "deliveryman");

        DEFAULT_SKILLS.put("strength", STONE);
        DEFAULT_SKILLS.put("stamina", FIELDS);
        DEFAULT_SKILLS.put("athletics", BUILDING);
        DEFAULT_SKILLS.put("adaptability", BUILDING);
        DEFAULT_SKILLS.put("dexterity", WORKSHOP);
        DEFAULT_SKILLS.put("creativity", WORKSHOP);
        DEFAULT_SKILLS.put("agility", WILDS);
        DEFAULT_SKILLS.put("focus", WILDS);
        DEFAULT_SKILLS.put("knowledge", LORE);
        DEFAULT_SKILLS.put("mana", LORE);
        DEFAULT_SKILLS.put("intelligence", LORE);
    }

    private final String label;

    Calling(final String label)
    {
        this.label = label;
    }

    private static void put(final Calling c, final String... ids)
    {
        for (final String id : ids)
        {
            DEFAULT_JOBS.put(id, c);
        }
    }

    public String label()
    {
        return label;
    }

    /** Jobs that are training, not a trade (students, pupils). */
    public static boolean isTraining(final String jobPath)
    {
        return "student".equals(jobPath) || "pupil".equals(jobPath) || "placeholder".equals(jobPath);
    }

    /**
     * @param jobPath      the path of the MineColonies job id, e.g. "farmer"
     * @param primarySkill the job's primary skill name, for jobs the table doesn't list (may be null)
     * @return the calling, or null for training jobs and jobs nothing maps
     */
    public static Calling ofJob(final String jobPath, final String primarySkill)
    {
        if (jobPath == null || isTraining(jobPath))
        {
            return null;
        }
        final Calling c = jobs.get(jobPath.toLowerCase(Locale.ROOT));
        if (c != null)
        {
            return c;
        }
        return primarySkill == null ? null : skills.get(primarySkill.toLowerCase(Locale.ROOT));
    }

    public static Calling parse(final String name)
    {
        if (name == null)
        {
            return null;
        }
        final String n = name.trim().toLowerCase(Locale.ROOT).replace("&", "and").replace(' ', '_');
        for (final Calling c : values())
        {
            if (c.name().equalsIgnoreCase(n) || c.label.toLowerCase(Locale.ROOT).replace("&", "and").replace(' ', '_').equals(n))
            {
                return c;
            }
        }
        return switch (n)
        {
            case "stone_and_ore", "stone_ore" -> STONE;
            case "building_and_hauling", "hauling" -> BUILDING;
            default -> null;
        };
    }

    /** Replaces the tables with the defaults plus datapack entries (called on datapack reload). */
    public static void reload(final Map<String, Calling> jobOverrides, final Map<String, Calling> skillOverrides)
    {
        final Map<String, Calling> j = new HashMap<>(DEFAULT_JOBS);
        j.putAll(jobOverrides);
        final Map<String, Calling> s = new HashMap<>(DEFAULT_SKILLS);
        s.putAll(skillOverrides);
        jobs = j;
        skills = s;
    }
}
