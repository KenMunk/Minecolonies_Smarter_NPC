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
    public static final ModConfigSpec.BooleanValue NPC_SIGNS;
    public static final ModConfigSpec.IntValue MAX_BOARD_SIGNS;
    public static final ModConfigSpec.IntValue CREW_OFFER_TICKS;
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

    public enum Careers
    {
        OFF, ADVISE, AUTO
    }

    public static final ModConfigSpec.EnumValue<Careers> CAREERS;
    public static final ModConfigSpec.DoubleValue APPRENTICE_XP_PER_PRACTICE;
    public static final ModConfigSpec.IntValue MAX_APPRENTICES_PER_MASTER;
    public static final ModConfigSpec.IntValue MIN_TRIAL_DAYS;
    public static final ModConfigSpec.IntValue HIRING_WINDOW_TICKS;
    public static final ModConfigSpec.IntValue MIN_TENURE_DAYS;
    public static final ModConfigSpec.IntValue DISCONTENT_DAYS;
    public static final ModConfigSpec.IntValue NOTICE_TICKS;
    public static final ModConfigSpec.IntValue RETENTION_TICKS;
    public static final ModConfigSpec.IntValue MAX_QUITS_PER_DAY;
    public static final ModConfigSpec.IntValue CAREER_DECISION_TICKS;

    public static final ModConfigSpec.BooleanValue CREWS;
    public static final ModConfigSpec.BooleanValue TRAVELERS_MAY_WORK;
    public static final ModConfigSpec.IntValue LARGE_BUILD_RESOURCES;
    public static final ModConfigSpec.IntValue MAX_CREW;
    public static final ModConfigSpec.IntValue MAX_CREWS_PER_COLONY;
    public static final ModConfigSpec.DoubleValue MAX_CREW_SPEEDUP;
    public static final ModConfigSpec.IntValue CONTRACT_DAYS;
    public static final ModConfigSpec.DoubleValue WAGE_SHARE;
    public static final ModConfigSpec.DoubleValue CREW_RECRUIT_DISCOUNT;

    public static final ModConfigSpec.BooleanValue MILITIA;
    public static final ModConfigSpec.BooleanValue TRAVELERS_MAY_ENLIST;
    public static final ModConfigSpec.IntValue MAX_MILITIA_PER_GUARD;
    public static final ModConfigSpec.DoubleValue MAX_MILITIA_SHARE;
    public static final ModConfigSpec.IntValue MUSTER_RANGE;
    public static final ModConfigSpec.IntValue MILITIA_LEASH;
    public static final ModConfigSpec.DoubleValue MILITIA_DAMAGE_FACTOR;
    public static final ModConfigSpec.DoubleValue WEAPON_LOSS_CHANCE;
    public static final ModConfigSpec.DoubleValue HAZARD_PAY_SHARE;
    public static final ModConfigSpec.DoubleValue TRAVELER_HAZARD_PAY_SHARE;
    public static final ModConfigSpec.IntValue HAZARD_PAY_GRACE_TICKS;
    public static final ModConfigSpec.DoubleValue MILITIA_RECRUIT_DISCOUNT;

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
        NPC_SIGNS = b.comment("Colonists who find no free slot on a board put up a new sign there (a sign item from their inventory or hut;",
                "they request one through MineColonies' request system when they have none).")
            .define("npcSigns", true);
        MAX_BOARD_SIGNS = b.comment("Most signs a board may have (yours included) before colonists stop adding more.")
            .defineInRange("maxBoardSigns", 16, 1, 64);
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

        b.push("careers");
        CAREERS = b.comment("Callings and apprenticeship. OFF: vanilla hiring, nothing else. ADVISE: preferences, apprenticeship, hiring by fit",
                "and complaints, but never quits on its own. AUTO: may also give notice, within the limits below.")
            .defineEnum("careers", Careers.AUTO);
        APPRENTICE_XP_PER_PRACTICE = b.comment("Base XP an apprentice (or crew helper) earns per 200 ticks of practice, before MineColonies' modifiers.")
            .defineInRange("apprenticeXpPerPractice", 1.0, 0.0, 100.0);
        MAX_APPRENTICES_PER_MASTER = b.defineInRange("maxApprenticesPerMaster", 1, 1, 8);
        MIN_TRIAL_DAYS = b.comment("Days an apprentice gives a trade before reconsidering.").defineInRange("minTrialDays", 2, 0, 30);
        HIRING_WINDOW_TICKS = b.comment("How long an opening in an auto-hire hut collects applicants before someone is hired, counted from when",
                "its [Hiring] sign goes up (or from the opening, when the colony has no board).")
            .defineInRange("hiringWindowTicks", 2400, 200, 48000);
        MIN_TENURE_DAYS = b.comment("Days in a job before discontent can start.").defineInRange("minTenureDays", 3, 0, 60);
        DISCONTENT_DAYS = b.comment("Days of low satisfaction before a worker acts on it.").defineInRange("discontentDays", 3, 1, 60);
        NOTICE_TICKS = b.comment("Notice period before a colonist leaves its job.").defineInRange("noticeTicks", 24000, 1200, 240000);
        RETENTION_TICKS = b.comment("How long a colonist who was paid to stay stays signed on.").defineInRange("retentionTicks", 120000, 1200, 2400000);
        MAX_QUITS_PER_DAY = b.comment("Most colonists per colony who may leave their jobs in one day.").defineInRange("maxQuitsPerDay", 1, 0, 50);
        CAREER_DECISION_TICKS = b.comment("How long a career decision collects feedback before it is learned from.")
            .defineInRange("careerDecisionTicks", 72000, 1200, 720000);
        b.pop();

        b.push("crews");
        CREWS = b.comment("Builders may hire jobless colonists (and travelers) as a paid crew on large builds.").define("crews", true);
        TRAVELERS_MAY_WORK = b.define("travelersMayWork", true);
        LARGE_BUILD_RESOURCES = b.comment("Smallest work order (total resources) a builder will hire a crew for.")
            .defineInRange("largeBuildResources", 1000, 0, 1000000);
        MAX_CREW = b.defineInRange("maxCrew", 3, 1, 3);
        CREW_OFFER_TICKS = b.comment("How long a builder's [Crew] offer collects volunteers (from the board and chat) before it decides.")
            .defineInRange("crewOfferTicks", 2400, 200, 48000);
        MAX_CREWS_PER_COLONY = b.defineInRange("maxCrewsPerColony", 2, 1, 20);
        MAX_CREW_SPEEDUP = b.comment("Cap on the crew speed multiplier.").defineInRange("maxCrewSpeedup", 2.0, 1.0, 5.0);
        CONTRACT_DAYS = b.comment("Days of wages a builder requests at a time.").defineInRange("contractDays", 2, 1, 10);
        WAGE_SHARE = b.comment("A day's wage as a share of the helper's recruit price.").defineInRange("wageShare", 0.1, 0.0, 1.0);
        CREW_RECRUIT_DISCOUNT = b.comment("Recruit price reduction per paid crew day, for travelers.").defineInRange("crewRecruitDiscount", 0.1, 0.0, 1.0);
        b.pop();

        b.push("militia");
        MILITIA = b.comment("During raids, guards may call up jobless colonists (armed from the warehouse) and enlist travelers.").define("militia", true);
        TRAVELERS_MAY_ENLIST = b.define("travelersMayEnlist", true);
        MAX_MILITIA_PER_GUARD = b.comment("Jobless colonists and travelers together, per guard.").defineInRange("maxMilitiaPerGuard", 2, 1, 2);
        MAX_MILITIA_SHARE = b.comment("Largest share of the colony's jobless adults under arms at once.").defineInRange("maxMilitiaShare", 0.5, 0.0, 1.0);
        MUSTER_RANGE = b.comment("Volunteers' homes (or the tavern) must be this close to the guard's post.").defineInRange("musterRange", 64, 8, 256);
        MILITIA_LEASH = b.comment("How far militia go from their guard to fight.").defineInRange("militiaLeash", 16, 4, 64);
        MILITIA_DAMAGE_FACTOR = b.comment("Share of the guard damage formula an untrained hand deals.").defineInRange("militiaDamageFactor", 0.75, 0.1, 2.0);
        WEAPON_LOSS_CHANCE = b.comment("Chance each warehouse weapon is lost (destroyed) when the militia stand down.")
            .defineInRange("weaponLossChance", 0.30, 0.0, 1.0);
        HAZARD_PAY_SHARE = b.comment("A jobless colonist's hazard pay per raid, as a share of its recruit price.").defineInRange("hazardPayShare", 0.25, 0.0, 2.0);
        TRAVELER_HAZARD_PAY_SHARE = b.comment("A traveler's hazard pay per raid, as a share of its recruit price.")
            .defineInRange("travelerHazardPayShare", 0.6, 0.0, 2.0);
        HAZARD_PAY_GRACE_TICKS = b.comment("How long hazard pay may take to arrive before the militia feel cheated.")
            .defineInRange("hazardPayGraceTicks", 24000, 1200, 240000);
        MILITIA_RECRUIT_DISCOUNT = b.comment("Recruit price reduction per paid raid, for travelers.").defineInRange("militiaRecruitDiscount", 0.2, 0.0, 1.0);
        b.pop();

        SPEC = b.build();
    }

    private Config()
    {
    }
}
