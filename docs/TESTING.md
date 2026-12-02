# Testing Smarter NPCs v0.1 in-game

## Run it

```
./gradlew runClient          # dev client with MineColonies, Structurize, BlockUI, Domum Ornamentum
./gradlew test               # unit tests (brain, features, sign text)
./gradlew runGameTestServer  # in-game test of the sign board on a real server
```

To use it in a normal instance instead: copy `build/libs/smarternpc-0.1.0.jar` into a NeoForge 21.1.243
instance that already has MineColonies 1.1.1300-1.21.1.

## Set up a test colony

1. Creative world, place the Town Hall, and build a **Builder's Hut** and at least one **crafting hut** (e.g. Sawmill,
   Stonemason, Blacksmith) with workers. Keep the huts fairly close together: colonists hear chat within 16 blocks.
2. **Need Board:** place a sign and write `[Need Board]` on its first line. Place 4–8 **blank** signs within 4 blocks of
   it. Within ~30 s the anchor turns dark blue and gets waxed: the board was recognized. `/smartnpc status` lists
   it with its slot count.
3. Give the builder a job that needs an item no hut has a recipe for yet (e.g. a schematic using oak stairs or fences
   while the Sawmill hasn't been taught them). When MineColonies hands that request to **you** (the player), it
   becomes a need.

## What you should see

| When | In game |
|---|---|
| A request reaches you | Log: `New need #N`. The requester asks nearby colonists in chat (`<Bob [Builder's Hut]> Alice, could your hut make 32 Oak Stairs?…`). |
| A few seconds later | The requester walks to the board and writes a `[Need]` sign (`Posted it on the board…` in chat). |
| A crafter who heard it or read the sign decides | Log: the candidates with heuristic, score and probability. If it chose LEARN: `<Alice [Sawmill]> I'll learn to make Oak Stairs at the Sawmill. [Good] [Bad] [Undo]`, and the sign switches to `[Learning]`. |
| MineColonies reroutes the request | The recipe appears in the hut's recipe list; the request leaves your list and the crafter makes it. |
| It's delivered | The sign switches to `[Done]` (then blanks after ~1 min), the requester thanks the helper, and the decision is learned from. |

### Experiment journals

- Put a **lectern with a book and quill** within 4 blocks of the `[Need Board]` anchor. That's the colony journal.
- When a crafter can't make a needed item in its own hut but the item is craftable, it writes a **LEAD** note and says
  it in chat (`<Carl [Stonemason's Hut]> My notes: LEAD Oak Stairs <- 6 Oak Planks (3x3 crafting). Not for my
  Stonemason's Hut. Need #3.`). Colonists who hear it, or later read it in the colony journal, learn about the need. A crafter
  whose hut *can* learn the recipe then decides as usual.
- Every crafter takes stock of its hut's recipe list (about once a minute, and when it visits the board) and writes a
  **KNOWN** note for recipes it hasn't noted yet (`KNOWN My Sawmill makes: Oak Stairs, Oak Fence, …`), one page per
  ~50 recipes. Recipes you teach a hut later get a follow-up note (`… also makes: …`). When someone asks for an item a
  listener has a KNOWN note about, that listener says so in chat.
- Learning writes a **LEARNED** note; when the decision closes, the learner writes a **RESULT** (OK / FAILED / UNDONE).
  These notes now feed the brain: a colonist who has read "FAILED" about an item is less eager to try it. KNOWN notes
  count as familiarity with an item (the note-count feature) but don't sway the outcome.
- A colonist with no book and quill **requests one** through MineColonies (you'll see it in the hut's requests). Its
  notes wait in its head until the book arrives. Journals are named `<Name>'s Journal`. Take one from a colonist's
  hut or inventory to read it.
- Colonists copy their notes into the lectern book when they visit the board (it's renamed `Colony Journal`), and
  read it when they study the board. Notes from another colony's books are ignored.
- **Pages respect the vanilla book limits**: at most 14 lines of 114 px and 1024 characters, measured with the game
  font's own glyph widths, so nothing is cut off when you open a journal. A long note continues on the next page
  (`[Note 26 p2]`), up to 4 pages, and is never split across two books.

### The library (multiple books)

- Place one or more **chiseled bookshelves** within 4 blocks of the `[Need Board]` anchor. `/smartnpc status` shows
  `library: lectern, N shelves, M volumes`.
- A full personal journal (less than 4 pages left) is retired: the colonist requests a new book and quill (named
  `<Name>'s Journal, Vol. 2`, …) and shelves the full one on its next board visit.
- When the colony journal on the lectern is full, a visiting colonist with a spare book and quill shelves the full
  volume and puts `Colony Journal, Vol. 2` on the lectern. Without a spare, it requests one.
- Studying the board means reading **every** volume on the lectern and shelves. If the shelves are full, a colonist
  says so in chat (once a day).
- `/smartnpc notes` lists every note; `/smartnpc citizen <name>` shows the citizen's journal and how many notes it knows.
- The brain's feature layout changed (v2), so a brain saved by v0.1 resets once on load.

- **Right-click** any colonist-written sign for details, including the feedback buttons.
- **Click** `[Good]` / `[Bad]` / `[Undo]` to train the brain. Undo also removes the learned recipe.
- Crafters also post a `[Can Make]` summary sign (`12/16 recipes`) when they visit the board.

## Charter: which hut may sell what (guards inspect)

- Each hut's claim to a recipe is graded:
  - **none:** MineColonies' own rule for the hut rejects it.
  - **general-purpose:** the Builder's/Miner's 2x2 module, which accepts any small recipe.
  - **specialist:** the hut's own rule covers it, e.g. a Kitchen and food.
  - **chartered:** a specialist whose datapack tags list the product.
- A recipe is **valid** in a hut if the hut has a claim and no other hut in the colony (level 1 or higher) has a
  stronger one. Equal claims are a shared trade. Colonists only learn valid recipes.
- **Guards inspect the recipes stored in every crafting hut** within 16 blocks of them, each recipe at most once a
  day. An invalid recipe gets a **citation**: the guard demands it be taken down
  (`<Gareth> By order of the watch: the Builder's Hut must take down Pumpkin Pie, since the Kitchen has the better
  claim to that trade.`).
  - **A recipe a colonist learned:** the worker complies on the spot (`Understood. I'll stop making Pumpkin Pie.`).
    The decision is penalized, a `TAKEN DOWN` note is written, and its need goes back on the board.
  - **A recipe you taught:** a `[Notice]` sign goes up on the Need Board, and colony members get chat buttons:
    **[Take down]** or **[Grant license]**. You have one in-game day (`citationGraceTicks`). After that the guard
    **suspends** the recipe: it's switched off in the hut, and you can switch it back on, but it gets cited again.
    With `guardsRevokePlayerRecipes` the guard removes it instead.
  - A licensed recipe is never cited again. Answering a citation requires hut-management rights (or op).
- `/smartnpc citations` lists every citation with its buttons. Right-clicking a `[Notice]` sign shows the same.

## Colonists judge their own recipes

Every few minutes, each crafting hut's worker reviews the hut's recipes (`/smartnpc recipes <name>` shows its view):

| Verdict | When |
|---|---|
| **needed** | someone in the colony is asking for the product now, the hut made it in the last 3 days (crafting tasks are watched), or the need it was learned for is still open |
| **liked** | not needed now, but the worker is fond of it: it's the hut's own trade, the worker is conservative ("might need it") or curious, it was used before, or the worker feels appreciated |
| **accident** | never used in over a day, nobody asks for it, and the worker isn't fond of it |
| **new** | less than a day old: too early to tell |

- **An accident the colonist learned itself:** dropped once the hut is half full or the recipe is 3 days old
  (`I think I learned Oak Fence by accident…`). The decision is penalized, and a `DROPPED` note is written.
- **A learned recipe that turns out to be needed:** the decision is rewarded.
- **Recipes you taught:** never touched. The worker only mentions now and then that it never uses one.

## Colonists approve (or object) before learning

Before a colonist commits to learning, the requester and colonists within earshot vote from their own needs:

- **For:** their hut has an open request for the product, or they asked for it.
- **Against:** the recipe would use materials their hut is itself waiting for, while the warehouse is short of them.
- **Their notes:** what they've written about the item leans them either way, and helpful colonists lean yes.

If the objections outweigh the support, the learner backs down (`Alright, I'll leave Oak Stairs for now.`).
Either way, the vote trains the brain. Voters don't rate the same learning again later.

LEARN decisions now stay open for a **review period** (`decisionTimeoutTicks`, 3 days) after their need is filled,
so ratings, thanks and the learner's own verdict still reach the brain.

## Colonists rate each other

When a colonist hears (at the time) or reads (in a journal or the library) that someone learned a recipe for an
open decision, it rates it once. Being the requester counts for it; RESULT notes about the item count for or against;
taking another hut's trade counts against, most of all for that hut's own workers; so does using the hut's last
recipe slot. Personality colours the rating. Each rating is NPC feedback for the brain (up to 4 raters per decision).
Strong opinions are said aloud (`<Bob> Nice work learning Oak Stairs, Alice.` / `<Carl> Alice, Pumpkin Pie belongs
to the Kitchen. The guards won't like that.`). `/smartnpc needs` shows `peers +0.35 (3)` on each decision.

## Thanking colonists (goodwill)

- Say it in chat: `thanks Alice`, `good job Bob`, `cheers everyone`… A colonist named in the message (within 32
  blocks) is thanked. If nobody is named, the nearest colonist within 6 blocks is. You can also click **[Thanks]** on
  a colonist's chat line, or use `/smartnpc thank <name>`.
- Goodwill (0–100%, `/smartnpc citizen <name>`) makes the colonist more helpful and diligent, which shows in its
  decisions and in politer chat. It adds an **Appreciated** factor to MineColonies happiness for 3 days.
- Thanks soon after a decision (within a day) also rewards that decision for the brain.
- Repeated thanks on the same day count less each time. Goodwill fades by about 7% per in-game day.

## Mass demand: petitions and protests (second neural network)

A **grievance** forms when two or more colonists share a need that has reached you (the same item requested by
several huts, or one request others have heard of or read about). Colonists who read a `[Petition]` on the board join
the cause too.

Every `councilIntervalTicks` (5 min) the colonists who share it hold a **council**. Each one decides with the
**mass-demand brain** (separate from the craft brain, saved alongside it) whether to **wait**, **petition** or
**protest**. Its inputs:
- personality and goodwill (thanks calm people down) and MineColonies happiness
- server sessions and in-game days the need has gone unmet, and how many share it
- whether they're directly affected, whether a petition is already up, broken promises
- how well past protests worked in this colony

The majority carries:

| Stage | What you see |
|---|---|
| grumbling | `<Bob> Still no Bread. There's 4 of us waiting. What do we do?` |
| petition | a `[Petition] / We need / Bread / 4 signed` sign on the Need Board, and a chat message to colony members with **[Promise] [Hear them out] [Disperse]** |
| protest | only after a petition, once the need has gone unmet for **2 sessions** (world loads) or **3 in-game days**, with **3+** colonists voting for it: they pick up torches and signs (their own, the hut's, the warehouse's, or improvised), stop working, gather around you inside the colony, and chant (`What do we want? Bread! When do we want it? Now!`) |

**How it ends:**
- **The need is met:** the protest dissolves with thanks, and every option that got them there is rewarded.
- **[Promise]:** the crowd goes home and waits `promiseTicks` (1 day). A broken promise lowers goodwill, and
  colonists remember it in later councils.
- **[Disperse]:** they leave grudgingly, and goodwill drops.
- **Hitting a protester:** the protest breaks up, goodwill drops sharply, and the brain learns that protesting here
  goes badly.
- **Time runs out** (`protestDurationTicks`, 2 min) **or you leave the colony:** they go home and may try again
  later.
- **Afterwards:** improvised torches and signs are put away, and protesters get back what they were holding.
  Protests also end cleanly when the server stops.

Protests are peaceful: protesters don't block, damage or follow you outside the colony. MineColonies still sends them
to sleep, eat or flee as usual. Turn the feature off with `protests = false`.

## Commands

| Command | |
|---|---|
| `/smartnpc status` | boards, needs, decisions, brain summary |
| `/smartnpc needs` | every tracked need and the decisions made about it |
| `/smartnpc citizen <name>` | personality, known needs, recipes this citizen learned |
| `/smartnpc feedback <id> good\|bad\|undo` | same as the chat buttons |
| `/smartnpc thank <name>` | thank a colonist (same as `[Thanks]` or saying "thanks <name>") |
| `/smartnpc recipes <name>` | how that citizen judges each recipe of its hut (needed / liked / accident / new) |
| `/smartnpc grievances` | shared unmet needs, their stage, and the mass-demand brain's stats |
| `/smartnpc grievance <id> promise\|hear\|disperse` | same as the chat buttons |
| `/smartnpc citations` | guard citations, with [Take down] / [Grant license] buttons |
| `/smartnpc citation <id> takedown\|license` | same as the buttons |
| `/smartnpc scan` (op) | scan colonies and boards right now instead of waiting |
| `/smartnpc brain info` / `reset` (op) | both networks' stats / both back to their heuristic priors |

## Config (`config/smarternpc-common.toml`)

`enabled`, `scanIntervalTicks` (200), `maxLearnedPerDay` (5), `decisionTimeoutTicks` (72000), `debugLog` (true),
board radius/slots/share, `talkRange` (16), `playerHearingRange` (32), `guildCharter` (true), `guardInspectRange` (16),
`guardsRevokePlayerRecipes` (false), `citationGraceTicks` (24000), `maxPeerRatings` (4), `protests` (true), `protestMinParticipants` (3),
`protestMinSessions` (2), `protestMinDays` (3), `protestDurationTicks` (2400), `promiseTicks` (24000),
`councilIntervalTicks` (6000).

## Known limits in v0.1

- Only requests that reach the player become needs; personal needs (food, tools for oneself) are not handled yet.
- Autonomy is on/off (`enabled`); there is no "propose and wait for approval" mode yet.
- Drop-box chests linked to `[Need]` signs, player-written `[Need]` signs, and the targeted "who to ask" decision
  are designed but not built yet.
- Sign updates after posting (`[Learning]`, `[Done]`) happen immediately, without the colonist walking back to the board.
- What colonists know from chat/board is kept in memory only; after a restart they re-learn it at the board.
