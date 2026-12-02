package com.kenmunk.smarternpc;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Server-side settings (config/smarternpc-common.toml). */
public final class Config
{
    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.BooleanValue ENABLED;
    public static final ModConfigSpec.IntValue SCAN_INTERVAL_TICKS;
    public static final ModConfigSpec.IntValue BOARD_SCAN_INTERVAL_TICKS;
    public static final ModConfigSpec.IntValue BOARD_SCAN_CHUNK_RADIUS;
    public static final ModConfigSpec.IntValue BOARD_SLOT_RADIUS;
    public static final ModConfigSpec.IntValue GLANCE_RANGE;
    public static final ModConfigSpec.IntValue TALK_RANGE;
    public static final ModConfigSpec.IntValue PLAYER_HEARING_RANGE;
    public static final ModConfigSpec.IntValue MAX_LEARNED_PER_DAY;
    public static final ModConfigSpec.IntValue DECISION_TIMEOUT_TICKS;
    public static final ModConfigSpec.IntValue MAX_NEED_SIGNS_PER_BUILDING;
    public static final ModConfigSpec.DoubleValue CAN_MAKE_BOARD_SHARE;
    public static final ModConfigSpec.IntValue VISIT_TIMEOUT_TICKS;
    public static final ModConfigSpec.BooleanValue DEBUG_LOG;
    public static final ModConfigSpec.BooleanValue GUILD_CHARTER;
    public static final ModConfigSpec.IntValue GUARD_INSPECT_RANGE;
    public static final ModConfigSpec.BooleanValue GUARDS_REVOKE_PLAYER_RECIPES;
    public static final ModConfigSpec.IntValue CITATION_GRACE_TICKS;
    public static final ModConfigSpec.IntValue MAX_PEER_RATINGS;
    public static final ModConfigSpec.BooleanValue PROTESTS;
    public static final ModConfigSpec.IntValue PROTEST_MIN_PARTICIPANTS;
    public static final ModConfigSpec.IntValue PROTEST_MIN_SESSIONS;
    public static final ModConfigSpec.IntValue PROTEST_MIN_DAYS;
    public static final ModConfigSpec.IntValue PROTEST_DURATION_TICKS;
    public static final ModConfigSpec.IntValue PROMISE_TICKS;
    public static final ModConfigSpec.IntValue COUNCIL_INTERVAL_TICKS;

    static
    {
        final ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.push("general");
        ENABLED = b.comment("Master switch. When false, citizens never learn recipes or use the board.")
            .define("enabled", true);
        SCAN_INTERVAL_TICKS = b.comment("How often each colony checks for stuck requests and makes decisions (ticks).")
            .defineInRange("scanIntervalTicks", 200, 20, 6000);
        MAX_LEARNED_PER_DAY = b.comment("Most recipes citizens may learn per colony per Minecraft day.")
            .defineInRange("maxLearnedPerDay", 5, 0, 1000);
        DECISION_TIMEOUT_TICKS = b.comment("How long a decision stays open for feedback before it is closed and learned from (ticks). 72000 = 3 MC days.")
            .defineInRange("decisionTimeoutTicks", 72000, 1200, 720000);
        DEBUG_LOG = b.comment("Log every decision with its candidates and scores.")
            .define("debugLog", true);
        b.pop();

        b.push("board");
        BOARD_SCAN_INTERVAL_TICKS = b.comment("How often loaded chunks around each colony are scanned for [Need Board] signs (ticks).")
            .defineInRange("boardScanIntervalTicks", 600, 40, 12000);
        BOARD_SCAN_CHUNK_RADIUS = b.comment("Chunk radius around the colony center to look for boards.")
            .defineInRange("boardScanChunkRadius", 8, 1, 32);
        BOARD_SLOT_RADIUS = b.comment("Blank signs within this many blocks of a [Need Board] anchor become board slots.")
            .defineInRange("boardSlotRadius", 4, 1, 8);
        GLANCE_RANGE = b.comment("Citizens passing within this many blocks of a board read its signs.")
            .defineInRange("glanceRange", 6, 2, 16);
        MAX_NEED_SIGNS_PER_BUILDING = b.comment("Most open [Need] signs one building may have at once.")
            .defineInRange("maxNeedSignsPerBuilding", 2, 1, 10);
        CAN_MAKE_BOARD_SHARE = b.comment("Largest share of a board's slots that [Can Make] signs may use.")
            .defineInRange("canMakeBoardShare", 0.34, 0.0, 1.0);
        VISIT_TIMEOUT_TICKS = b.comment("A citizen gives up walking to the board after this many ticks.")
            .defineInRange("visitTimeoutTicks", 1200, 100, 12000);
        b.pop();

        b.push("chat");
        TALK_RANGE = b.comment("Citizens can only talk to citizens within this many blocks.")
            .defineInRange("talkRange", 16, 2, 128);
        PLAYER_HEARING_RANGE = b.comment("Players within this many blocks of a speaking citizen see the message. 0 = off.")
            .defineInRange("playerHearingRange", 32, 0, 512);
        b.pop();

        b.push("charter");
        GUILD_CHARTER = b.comment("Guild charter: a hut may not keep or learn a recipe another hut in the colony has a stronger claim to",
                "(claims: general-purpose 2x2 module < specialist hut < specialist whose datapack tags list the product).",
                "MineColonies' own per-hut recipe rules are always respected.")
            .define("guildCharter", true);
        GUARD_INSPECT_RANGE = b.comment("Guards within this many blocks of a crafting hut inspect its stored recipes. 0 = no inspections.")
            .defineInRange("guardInspectRange", 16, 0, 64);
        GUARDS_REVOKE_PLAYER_RECIPES = b.comment("When a citation for a player-taught recipe passes its deadline: true = the guard removes",
                "the recipe, false = the guard suspends it (switches it off in the hut; you can switch it back on or grant a license).")
            .define("guardsRevokePlayerRecipes", false);
        CITATION_GRACE_TICKS = b.comment("How long the player has to answer a citation (take the recipe down or license it). 24000 = one day.")
            .defineInRange("citationGraceTicks", 24000, 1200, 240000);
        b.pop();

        b.push("social");
        MAX_PEER_RATINGS = b.comment("Most colonists who rate one learning decision (each rating is NPC feedback for the brain).")
            .defineInRange("maxPeerRatings", 4, 0, 20);
        b.pop();

        b.push("grievances");
        PROTESTS = b.comment("Colonists who share an unmet need may petition and, eventually, protest: they gather around a colony member",
                "with torches and signs, demanding the need be met. Non-violent; they stop working while protesting.")
            .define("protests", true);
        PROTEST_MIN_PARTICIPANTS = b.comment("Fewest colonists who must vote to protest before a protest happens.")
            .defineInRange("protestMinParticipants", 3, 2, 50);
        PROTEST_MIN_SESSIONS = b.comment("A need must stay unmet across this many server sessions (world loads) before a protest...")
            .defineInRange("protestMinSessions", 2, 0, 50);
        PROTEST_MIN_DAYS = b.comment("...or for this many in-game days (for servers that rarely restart).")
            .defineInRange("protestMinDays", 3, 0, 100);
        PROTEST_DURATION_TICKS = b.comment("Longest a protest lasts before the crowd goes home.")
            .defineInRange("protestDurationTicks", 2400, 200, 24000);
        PROMISE_TICKS = b.comment("How long a promise to meet the need buys before the colonists count it as broken.")
            .defineInRange("promiseTicks", 24000, 1200, 240000);
        COUNCIL_INTERVAL_TICKS = b.comment("How often colonists sharing a grievance talk it over (and vote).")
            .defineInRange("councilIntervalTicks", 6000, 600, 72000);
        b.pop();

        SPEC = b.build();
    }

    private Config()
    {
    }
}
