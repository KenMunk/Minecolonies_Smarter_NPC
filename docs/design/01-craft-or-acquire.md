# Feature 1: Craft-or-Acquire Decisions

Targets: Minecraft 1.21.1, NeoForge 21.1.243, MineColonies 1.1.1300-1.21.1
(deps from its POM: Structurize 1.0.810, BlockUI 1.0.199, Domum Ornamentum 1.0.223).

## The gap

In MineColonies, an item need becomes a **request**. The request system passes it to resolvers in this order:

1. Warehouse resolvers: the warehouse has it, so a deliveryman brings it.
2. Crafting resolvers: a crafter hut already has a recipe for it, so it gets crafted.
3. Player resolver: nobody can do it, so the player is asked.

Step 3 is where citizens act helpless today. Nobody ever asks "could one of us learn to make this?". Only the player
teaches recipes. This feature adds that decision, and the communication it needs.

## Verified MineColonies hooks (from the 1.1.1300 jar)

| Need | API |
|---|---|
| Requests nobody in the colony can resolve | `IRequestManager.getPlayerResolver()` (assigned requests), `getRetryingRequestResolver()` |
| Citizen inventory / job / home | `ICitizenData.getInventory()`, `getWorkBuilding()`, `getJob()`, `getHomeBuilding()` |
| Building inventory | `IBuilding.getHandlers()` → `List<IItemHandler>` |
| Warehouse stock | `IWareHouse.getTileEntity()` → `AbstractTileEntityWareHouse.getMatchingItemStacksInWarehouse(Predicate)` |
| Recipes a crafter *could* learn | `RecipeAnalyzer.findRecipes(buildVanillaRecipesMap(...), module, level)` |
| Can it learn one more? | `ICraftingBuildingModule.canRecipeBeAdded(token)`: slot cap = 2^level × research `RECIPES` effect, plus compatibility |
| Teach a recipe (same path as the player GUI) | `RecipeStorage.builder()…build()` → `IColonyManager.getInstance().getRecipeManager().checkOrAddRecipe(storage)` → `module.addRecipe(token)` |
| Re-route the request after learning | `IRequestManager.reassignRequest(token, excluded)` |
| Who a crafting resolver serves | `AbstractCraftingRequestResolver.canResolveRequest`: a **private** crafter serves only requests from its own building (same location); a **public** crafter serves any building, its own included |

Teaching goes through `addRecipe`, so MineColonies' own limits still apply: recipe slots, research, and
which jobs may learn which recipe types. A citizen can never learn more than a player could teach.

## Core constraint: a citizen crafts only in its own job building

A citizen can use only the crafting modules of **its own work building** (`ICitizenData.getWorkBuilding()`).
It never learns into or crafts with another citizen's building. Anything outside its own building goes
through the **request system**: the warehouse, other huts' crafters, and finally the player.

Each decision therefore has exactly two kinds of action, and both go through the request system:

| Action | What happens | How the request system is involved |
|---|---|---|
| `LEARN(recipe)` | the citizen teaches a recipe to a crafting module of **its own** building | the request is reassigned; the building's own crafting resolver (private or public) now picks it up and the citizen crafts it |
| `DEFER` | the citizen keeps using the request system as-is | the request stays open (or is created, for a personal need) and MineColonies routes it: warehouse, another hut's crafter, or the player as the last resort |

`DEFER` replaces the earlier "wait for the player" option. Waiting is no longer passive: other huts, the
warehouse or the player can still fill the request, and it is rewarded on how well that went.

## Decision tree

The fixed rules are cheap and certain, so they run first. The neural net only makes the judgment calls.

```
NEED(item, qty, urgency) of citizen C, whose work building is B
 ├─ 1. In C's own inventory?                     → use it                          [rule]
 ├─ 2. In B's racks/chests?                       → fetch it                        [rule]
 ├─ 3. Request system can already fill it?        → DEFER, no decision needed      [rule]
 │       (warehouse stock, or some hut, B included, already has a recipe; MineColonies routes it)
 ├─ 4. Can a crafting module of B learn a recipe for it?  (findRecipes on B's modules + canRecipeBeAdded)
 │       no  → DEFER (it will reach the player); remember the frustration (memory event)
 │       yes → one LEARN candidate per (module of B, recipe), with ingredient feasibility
 │             = coverage from C's inventory, B, and the warehouse
 │               (+ one level of sub-crafting via recipes B already knows)
 ├─ 5. SCORE all LEARN candidates + the DEFER option                               [learned scorer]
 └─ 6. Commit: LEARN → addRecipe on B → reassign request → board DONE → memory
               DEFER → leave or create the request → board NEED stays visible to others
```

**Trigger (v1):** a request reaches the player resolver (nobody in the colony can fill it) **and** the
requesting building has a crafting module. The decision is made by that building's worker.

**Helpers (still own-building only):** other crafters who learned of a `NEED`, by reading the sign board
or being asked in chat, run the same tree for **their own** building. If one learns, its public crafting resolver can now take the
request, and the request system routes it there. Nobody ever crafts in someone else's hut.

### Scorer inputs, per (citizen, recipe) candidate
- **Personality** (fixed per citizen): curiosity, diligence, helpfulness, conservatism
- **Capability**: the crafter's relevant skill levels, building level, free recipe slots
- **Feasibility**: share of ingredients on hand, sub-craft depth needed, tool requirement met
- **Demand memory**: how often this item was requested recently (decaying counter), urgency, how long it has been stuck
- **Opportunity cost**: slots left after learning; whether the recipe duplicates an existing output
- **Social**: relationship with the requester, whether the requester is the citizen's own building

These inputs feed the self-training scorer described in "Learning system" below.

## Recipe ownership

- **Stored per building.** Learned recipes live in the crafting module, so all MineColonies crafting,
  request resolving and GUI behavior works unchanged.
- **Tracked per citizen.** Each citizen carries a `RecipeKnowledge` record (NeoForge data attachment, saved):
  recipes they learned or have crafted, proficiency (number of successful crafts), when learned, and which
  building it was taught to. The mod also tags each recipe it adds with the citizen who learned it.
  Player-taught recipes are never touched.
- This record supplies scorer inputs ("I already know something similar") and identifies who to
  credit when feedback arrives.

## Learning system (self-training scorer)

The scorer both **identifies the recipe** (it ranks candidates) and **decides whether to learn** (it ranks
them against the `DEFER` option). It trains continuously in-game from three feedback sources.

### Framing: a contextual bandit with delayed reward
- **Candidates** come from rules: every (crafting module **of the citizen's own building**, recipe) where
  the recipe output matches the need and `canRecipeBeAdded` passes, plus one `DEFER` action. `DEFER`
  gets its own features: warehouse stock, whether another hut can craft it, how long similar requests
  took recently.
- **Encoder:** each candidate becomes a fixed, versioned feature vector (the inputs listed above).
- **Network:** a small MLP in pure Java scores each candidate with its *expected reward*.
  `score = heuristic(x) + net(x)`: the hand-tuned utility is the starting point and the network learns
  corrections on top of it. Day one behavior is therefore sensible, not random.
- **Selection:** softmax over scores. Personality sets the temperature: curious citizens explore
  more, conservative ones mostly take the top-scored option.
- **Shared brain, individual personalities:** one network per world ("colony culture") learns from
  every citizen's experience. Personality and knowledge are *inputs*, so citizens still behave
  differently. A per-citizen adapter can be added later if individuals need to drift further apart.

### Decision ledger
Every decision is saved with: id, citizen, request token, feature vectors of all candidates, chosen
index, and selection probability. It stays **open** while feedback arrives and **closes** when the request
is resolved or after a timeout (default 3 MC days). Closing it produces one training sample.

### Feedback sources → reward
| Source | Signal | Reward (default, configurable) |
|---|---|---|
| **Crafting exploration results** (automatic) | request fulfilled using the learned recipe | +1.0, more if fast |
| | recipe reused later for other requests | +0.2 per use, credited back to the original decision while open |
| | could not craft (missing ingredients or tool), request cancelled | −0.5 |
| | slot used, recipe never used before timeout | −0.5 |
| | chose `DEFER` and the request system filled it (warehouse or another hut) | +0.5, scaled down the longer it took |
| | chose `DEFER` and it fell to the player | −0.2, or a small + if the player filled it quickly |
| | chose `DEFER` while a LEARN candidate had all ingredients on hand | −0.3 (a missed chance to be self-sufficient) |
| **Minecraft chat** (player) | clickable buttons on the announcement: `[Good] [Bad] [Undo]` | +1.5 / −1.5 / −2.0 and the recipe is removed |
| | `/smartnpc feedback <id> good\|bad` command | same |
| **Other NPCs** | requester received the item (weighted by relationship to the learner) | +0.3 × relationship |
| | building-mates: recipe slot filled up while their own requests were stuck | −0.3 |
| | peer review: other `COULD_LEARN` candidates agree it was the best choice | ± small |

Chat feedback uses clickable components, not free text, so the system stays language-free as agreed.
Player rewards weigh the most because they are the rarest and most deliberate signal.

### Training
- When a ledger entry closes, run an online update on the chosen candidate (MSE between predicted and
  actual reward) and push the sample into a **replay buffer** (~2k samples). Each update also replays
  a small mini-batch so new lessons don't erase old ones.
- Adam, L2 regularization, gradient clipping, and a capped number of updates per tick (the network is tiny,
  roughly a few thousand weights, so this runs on the server thread).
- Weights, optimizer state and the replay buffer are saved in the world folder. `/smartnpc brain export`
  writes JSON for offline analysis, `/smartnpc brain reset` restores the heuristic prior.

### Guardrails the network cannot override
- MineColonies limits (slots, research, job compatibility) and the rules part of the tree.
- Config `autonomy = off | propose | auto` (default `auto`, with Undo in every announcement).
- Rate limit: at most N recipes learned per colony per MC day.
- Never removes player-taught recipes.

## Communication: visible, in-world channels only

Nothing is telepathic. A colonist knows about a need only if it **read it on a sign** or **was told in chat**.
Both channels are visible to the player and carry the same message types:

| Message | Meaning |
|---|---|
| `NEED`  | item, qty, urgency, requester |
| `HAVE`  | "I or my building hold N of it" |
| `CAN_CRAFT` | "my building knows a recipe" (the request system routes to it on its own) |
| `COULD_LEARN` | "I could learn a recipe for it **in my own building**" |
| `CLAIM` | "I'll learn it in my building"; others back off |
| `DONE` / `FAILED` / `THANKS` | outcome; becomes a memory event and NPC feedback |

Each citizen keeps a `KnownNeeds` memory: the needs it has learned of, from which channel, and when.
Helpers only consider needs they know about, so who hears about a need decides who helps.

### Channel 1: the Need Board (Minecraft signs)

**Setup (by the player):** the player places a sign whose first line is `[Need Board]`.
That is the anchor, so the player chooses where boards go. Every **blank** sign within 4 blocks of it is a board slot.
**Any colonist who comes to post and finds no free slot puts up a sign of its own** next to the board: a standing sign
on solid ground within the slot radius, facing the same way as the anchor. The sign comes from the colonist's
inventory or hut. With none, it requests one (any wood) through the request system. A colonist only does this while
standing at the board, and a board holds at most `maxBoardSigns` signs (default 16). Colonists never break blocks. A
colony can have several boards; colonists use the nearest.

#### Sign protocol (SignShop-style)

The signs follow the conventions of the SignShop plugin. Line 1 is a **bracketed keyword** naming the
operation, the following lines hold the details, and a sign can be **linked to a chest** so items really
change hands. Colonists and players read and write the same format, so a sign is a small public
transaction, not a notice.

```
[Need]            [Can Make]         [Learning]         [Done]
32 Oak            Carpenter          Oak Planks         32 Oak
Planks            12/16 recipes      for #17            Planks
Bob #17           Alice              Alice              Bob #17
```

| Keyword | Written by | Lines 2–3 | Line 4 | Linked chest |
|---|---|---|---|---|
| `[Need]` | a colonist (its `NEED`) | qty + item (wraps across both lines) | requester + need id | **Drop box**: items put in by a player or colonist fill the need |
| `[Can Make]` | the worker of a crafting building, **one sign per building** | building name + `used/max recipes` (or `FULL`) | crafter name | none |
| `[Learning]` | a colonist (its `CLAIM`) | the recipe being learned + need id | crafter name | none |
| `[Done]` | a colonist | what was delivered | requester + need id | none; wiped after a while |

- **Keyword color as confirmation (as in SignShop):** when the mod recognizes a sign, line 1 turns colored
  (`[Need]` blue, or red with glow ink if urgent; `[Can Make]` green). An unrecognized or malformed sign
  stays plain black, so players can see at a glance whether the system accepted it.
- **Click for details:** right-clicking a recognized sign prints the full entry in chat: full item name,
  requesting building, how long it has been open, and who claimed it. Colonist `[Learning]` signs also show
  `[Good] [Bad] [Undo]` there. This gets around the ~15 characters per line limit.
- **`[Can Make]` doubles as a skills directory:** a colonist checking the board learns who already makes what,
  which is exactly the input it needs to decide **who to ask** in chat. Right-clicking it lists the
  building's recipes in chat. The sign itself never lists recipes one by one.

#### Sign budget: respect the recipe limit and never cover a building

A crafting building's recipe capacity is limited by MineColonies (from `AbstractCraftingBuildingModule.getMaxRecipes`):

`max = floor( 2^buildingLevel × (1 + research RECIPES effect) × (5 if canLearnManyRecipes else 1) )`

That is 2 recipes at level 1 and 32 at level 5, or 160 for "many recipes" buildings. A sign per recipe would
bury a building, so signs follow fixed budgets:

- **One `[Can Make]` sign per crafting building, at most.**
  ```
  [Can Make]
  Carpenter
  12/16 recipes
  Alice
  ```
  It shows `used/max recipes`, so the limit itself is visible. At `FULL`, colonists stop asking that crafter
  to learn anything new (it has no `LEARN` candidates anyway, because `canRecipeBeAdded` fails).
  Right-clicking it lists the building's full recipe list in chat. The count comes from
  public API (`getRecipes`, building level, research effects, `canLearnManyRecipes`). The exact "active"
  count lives in a private method, so it's read by reflection, falling back to recipes minus disabled.
- **The learning limit is never bypassed.** Learning always goes through `addRecipe` → `canRecipeBeAdded`,
  which enforces this same cap.
- **One need = one sign for its whole life.** `[Need]` → `[Learning]` → `[Done]` rewrites the same sign,
  never a new one.
- **Board slots are shared by priority:** `[Need]` first (urgent before normal), then `[Learning]`/`[Done]`,
  then `[Can Make]`. `[Can Make]` signs together may use at most 1/3 of a board's slots (configurable) and
  are the first to be overwritten when a `[Need]` has no slot.
- **Per-requester cap:** a building can have at most 2 open `[Need]` signs at once (configurable). Any
  further needs go to chat or wait for a slot.
- **Signs live only on boards, never on huts.** Colonists write on blank signs at a board and, when those are all
  taken, put up their own there. A board never grows past `maxBoardSigns`.
- **Chest linking:** a board slot is a blank sign attached to a chest, or linked by right-clicking the chest
  and then the sign with redstone, as in SignShop. Items deposited into a `[Need]` drop box move into the
  requesting building, and the MineColonies request is marked as fulfilled, the same as a player handing
  items over. (To verify during implementation: `IRequestManager.overruleRequest` / `IBuilding.forceTransferStack`.)
- **Player-written signs (later):** because the format is shared, a player could write `[Need]` signs
  that colonists respond to, with crafted items delivered to the linked chest. Not in v1.

Lifecycle of a need on the board:
`[Need]` → `[Learning]` (if a crafter claims it) → `[Done]` (then wiped), or wiped when it expires. When
every slot is full, a new post replaces the oldest `[Done]` or expired sign, or the citizen falls back to chat.
Colonist-written signs are waxed so players can't edit them by accident.

**Posting takes walking.** The citizen walks to the board (a new citizen AI task) to post. That walk
is a real cost: an urgent need goes now, a minor one waits for the next time the citizen is idle or nearby.

**Reading takes presence.** A citizen reads every sign on a board when it passes within ~6 blocks
(a cheap periodic check, no extra pathing). Curious and helpful personalities also make deliberate trips to
the board, so personality shows up as visible behavior.

**Glance vs. study (NPCs read the same data players click for).** Passing within ~6 blocks, a colonist
*glances*: it learns only what's printed on the signs. A deliberate stop at the board lets it *study*: a few
seconds per sign, and it gets the same details a player's right-click shows (e.g. a building's full
recipe list). What was read goes into memory with a timestamp and can go out of date.

**Source of truth:** board entries are saved per colony and keyed by sign position, and the sign text is
written from that data. If the player breaks or edits a sign, the entry leaves the board. The underlying
MineColonies request is not affected.

**Hooks:** vanilla `SignBlockEntity` (`setText(SignText, front)`, `setWaxed`), and
`EntityCitizen.getCitizenAI().addTransition(new AITarget<>(state, condition, supplier, tickRate))`,
the same mechanism MineColonies uses to add its own wander, sleep, sick and mourn tasks.

### Channel 2: colonist-to-colonist chat

Colonists message each other in normal Minecraft chat, so players can follow along:

```
<Bob [Sawmill]> Alice, do you have 32 Oak Planks? The Builder needs them.
<Alice [Carpenter]> Not on hand, but I could learn to make them at my workshop.
<Alice [Carpenter]> I'll learn Oak Planks at the Carpenter's Hut.  [Good] [Bad] [Undo]
<Bob [Sawmill]> Thanks, Alice!
```

- **Templated text, not a language model.** Each message type has several phrasing variants in the lang
  file, chosen by personality (polite, blunt, chatty). This fits "skip language for now" and can be translated.
- **Not telepathy:** a citizen can message another one within talk range (default 16 blocks) or when they
  meet (tavern, shared routes, the board). Anyone farther away has to be reached through the board.
- **Who to ask** is the citizen's choice: someone whose building made related items before, someone it has a
  good relationship with, or whoever is nearby. v1 uses a heuristic; it becomes the brain's next learned
  decision later.
- **Players see it** by config: `npcChat = nearby | colony | off` (default `nearby`, the vanilla chat
  range around the speaker), rate-limited per citizen.
- **Feedback:** the colonist's `CLAIM` message carries the `[Good] [Bad] [Undo]` buttons. NPC replies such as
  `THANKS` (or a complaint) are the "Other NPCs" feedback for the learning system.

## Experiment journals (book and quill)

**Problem:** a crafter often finds that an item *can* be crafted, but not by a recipe its own job building accepts.
For example, the Stonemason sees that Oak Stairs come from 6 Oak Planks on a 3x3 grid, but only a wood-working hut can
learn that recipe. Today that discovery is thrown away. With journals, the colonist writes it down, and a colonist whose
job *is* compatible can read it and learn the recipe into its own building.

### What gets written
Each note is one page of a real `minecraft:writable_book` (100 pages, 1,024 characters each), so players can read it:

| Note | Written when | Example page |
|---|---|---|
| `LEAD` | the item is craftable, but no recipe fits the writer's own building | `[Note 23] LEAD Oak Stairs <- 6 Oak Planks (3x3 crafting). Not for my Stonemason's Hut. Need #17. -Carl, day 12` |
| `LEARNED` | the writer learned a recipe | `[Note 24] LEARNED Oak Stairs at Sawmill, 80% of ingredients on hand. -Alice` |
| `RESULT` | the decision closes | `[Note 25] RESULT Oak Stairs: 32 delivered to Builder in 0.6 days. OK` / `FAILED: missing Oak Planks` / `UNDONE by player` |
| `KNOWN` | a crafter takes stock of recipes its hut already has (player-taught or pre-existing) and finds some it hasn't noted | `[Note 26] KNOWN My Sawmill makes: Oak Stairs, Oak Fence, Oak Door. -Alice, day 12` |

The `[Note N]` tag links the page to the saved note, which holds the structured facts (recipe, item, need id, outcome).
**Knowledge travels only with the book.** A colonist knows a note only after reading a copy that contains that page.
Tearing a page out of a copy removes the note from that copy. Pages the player writes themselves are ignored (for now).

### Where the books are
- **Personal journal:** a colonist who experiments carries a book and quill in its own inventory and writes notes
  immediately. If it has none, it asks for one through the **request system** (warehouse, crafter, then player,
  like any other request). Until the book arrives it can't take notes. When a journal is full, it requests a new one.
- **Colony journal on a lectern at the Need Board:** the player places a lectern with a book and quill within the
  board's slot radius. When a colonist visits the board, it copies its new notes into the lectern book. Studying the
  board includes reading the lectern book. If the book is taken off the lectern, nothing gets shared that way.
- **In chat:** when a colonist asks around about a need and has a relevant note, it mentions it, for example
  `My notes say a Sawmill could make Oak Stairs from 6 Oak Planks.` Listeners within talk range learn that note.
- **Same colony only:** notes are tagged with their colony. A book from another colony teaches nothing.

### How notes feed decisions
- A `LEAD` tells the reader about a need it may never have heard of. A reader whose own building is compatible then
  makes the normal LEARN/DEFER decision for that need. This is how an incompatible discovery reaches the right job.
- `RESULT` notes become brain inputs: what the reader's notes say about this recipe (worked, failed, undone) and how
  many notes it has read about it. A colonist who read "FAILED: missing tool" is less likely to repeat the mistake.
  (Feature layout v2: the saved brain resets once when this ships.)

## Performance

- Inventory snapshot per colony (item → count, by location), rebuilt at most every ~30 s and invalidated on
  deliveries. Warehouse scans are not cheap.
- `buildVanillaRecipesMap` is built once per server or datapack reload and cached.
- Scan for stuck requests every ~10 s. Run at most N decisions per colony tick.

## Decisions

- **Decided:** recipes stored per building, tracked per citizen.
- **Decided:** the scorer self-trains in-game from chat, crafting results, and NPC feedback.
- **Decided:** citizens learn and craft only in their own job building. Everything else goes through the
  request system, and the "wait" option is `DEFER` to the request system.
- **Assumed (revisit):** helper crafters may learn into *their own* building after seeing a board `NEED`.
- **Decided:** communication is in-world only: Minecraft signs for the Need Board, and colonist-to-colonist
  text chat.
- **Decided:** signs use a SignShop-style protocol: bracketed keyword on line 1, details below, chests
  linkable as drop boxes.
- **Decided:** signs respect the recipe limit and a sign budget: one `[Can Make]` per building showing
  `used/max`, one sign per need for its whole life, need-first
  slot priority.
- **Decided:** all colonists can put up signs: one who finds a board full places a sign of its own there, from a
  sign item it has or requests. *(follow-up)*
- **Assumed (revisit):** the player places the `[Need Board]` anchor (colonists don't start boards). A board holds at
  most `maxBoardSigns` signs. Chat needs talk range (16 blocks). Chat text is templated and picked by personality.
- **Assumed (revisit):** autonomy defaults to `auto` with an Undo button. v1 handles only requests escalated
  to the player. Citizens never unlearn recipes in v1.
