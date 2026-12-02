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
- Learning writes a **LEARNED** note; when the decision closes, the learner writes a **RESULT** (OK / FAILED / UNDONE).
  These notes now feed the brain: a colonist who has read "FAILED" about an item is less eager to try it.
- A colonist with no book and quill **requests one** through MineColonies (you'll see it in the hut's requests). Its
  notes wait in its head until the book arrives. Journals are named `<Name>'s Journal`. Take one from a colonist's
  hut or inventory to read it.
- Colonists copy their notes into the lectern book when they visit the board (it's renamed `Colony Journal`), and
  read it when they study the board. Notes from another colony's books are ignored.
- `/smartnpc notes` lists every note; `/smartnpc citizen <name>` shows the citizen's journal and how many notes it knows.
- The brain's feature layout changed (v2), so a brain saved by v0.1 resets once on load.

- **Right-click** any colonist-written sign for details, including the feedback buttons.
- **Click** `[Good]` / `[Bad]` / `[Undo]` to train the brain. Undo also removes the learned recipe.
- Crafters also post a `[Can Make]` summary sign (`12/16 recipes`) when they visit the board.

## Commands

| Command | |
|---|---|
| `/smartnpc status` | boards, needs, decisions, brain summary |
| `/smartnpc needs` | every tracked need and the decisions made about it |
| `/smartnpc citizen <name>` | personality, known needs, recipes this citizen learned |
| `/smartnpc feedback <id> good\|bad\|undo` | same as the chat buttons |
| `/smartnpc scan` (op) | scan colonies and boards right now instead of waiting |
| `/smartnpc brain info` / `reset` (op) | network stats / back to the heuristic prior |

## Config (`config/smarternpc-common.toml`)

`enabled`, `scanIntervalTicks` (200), `maxLearnedPerDay` (5), `decisionTimeoutTicks` (72000), `debugLog` (true),
board radius/slots/share, `talkRange` (16), `playerHearingRange` (32).

## Known limits in v0.1

- Only requests that reach the player become needs; personal needs (food, tools for oneself) are not handled yet.
- Autonomy is on/off (`enabled`); there is no "propose and wait for approval" mode yet.
- Drop-box chests linked to `[Need]` signs, player-written `[Need]` signs, and the targeted "who to ask" decision
  are designed but not built yet.
- Sign updates after posting (`[Learning]`, `[Done]`) happen immediately, without the colonist walking back to the board.
- What colonists know from chat/board is kept in memory only; after a restart they re-learn it at the board.
