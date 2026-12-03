# Feature 3: Builder Crews

Targets: Minecraft 1.21.1, NeoForge 21.1.243, MineColonies 1.1.1300-1.21.1 (same as Features 1–2).
Builds on Feature 2: jobless adults, relationships, practice XP, and recruit-style pricing.

## The gap

A MineColonies builder works alone. A level 4–5 hut or a Town Hall is thousands of blocks, placed one at a time.
Meanwhile the colony's jobless adults (Feature 2) and the travelers sitting in the tavern have nothing to do.
There is no way for anyone to lend the builder a hand, short of building a second Builder's Hut, and that hut only
takes its own work orders.

This feature lets a builder act like a **general contractor** on large projects. It hires jobless adults and
travelers as a paid crew, and the crew speeds up the build. The builder pays them, and it gets the wages the way it
gets everything else: by **requesting them through MineColonies' request system**. If nobody supplies the wages,
there is no crew. A traveler works a shift or two, takes its pay, and goes back to idling at the tavern until it
moves on or is recruited.

## Verified MineColonies hooks (from the 1.1.1300 sources)

| Need | API |
|---|---|
| Build speed: placing | `AbstractEntityAIStructure.structureStep` sets the per-block delay to `15 × 10 / (getPlaceSpeedLevel()/2 + 10) × (1 − BLOCK_PLACE_SPEED research)`: 15 ticks at skill 0, ~4 at 50, ~2.5 at 99. For builders, `EntityAIStructureBuilder.getPlaceSpeedLevel()` returns the primary skill (Adaptability). |
| Build speed: clearing | `EntityAIStructureBuilder.getBlockMiningTime(state, pos)`, the builder's own override (public) |
| Build stages | `BuildingProgressStage`: `CLEAR`, `BUILD_SOLID`, `WEAK_SOLID`, `CLEAR_WATER`, `CLEAR_NON_SOLIDS`, `DECORATE`, `SPAWN`, `REMOVE`, `REMOVE_WATER`. A `MISSING_ITEMS` result means the builder is waiting for materials. |
| How big is the job? | `IBuilderWorkOrder.getAmountOfResources()` (the total the work order needs), `getLocation()`, `getTargetLevel()` |
| Are the materials in? | `BuildingResourcesModule.getNeededResources()` → `BuildingBuilderResource`: `getAmount()`, `getAvailable()`, `getAmountInDelivery()` |
| The builder files a request | `IBuilding.createRequest(builderCitizen, new Stack(item, count, minCount), async)` → `IToken`. It goes through the usual resolvers (warehouse, then crafters, then the player) and shows in the hut's request list. State via `IRequestManager.getRequestForToken(token).getState()`. |
| Items in a hut / a citizen | `IBuilding.getHandlers()`, `ICitizen.getInventory()`; `InventoryUtils.getItemCountInItemHandler`, `attemptReduceStackInItemHandler`, `addItemStackToItemHandler` |
| Travelers | `IVisitorData extends ICitizenData` (skills, inventory). Via `colony.getVisitorManager().getVisitor(id)`; they live at the tavern (`TavernBuildingModule`, up to 3 × tavern level). Their AI states `IDLE / WANDERING / SITTING / COMBAT` run on `entity.getEntityStateController()`, which accepts extra transitions. |
| How long a traveler stays | `EntityAIVisitor.reduceTime`: saturation −0.02 every 50 ticks. At 0, the traveler leaves (about two in-game days from full). |
| A traveler's price | `IVisitorData.getRecruitCost()` / `setRecruitCosts(stack)`, drawn from the `colony/recruitment_items` datapack (Feature 2) |
| Recruiting a traveler | `RecruitmentInteraction.onServerResponseTriggered`: the recruit fee is removed from the player's inventory and **destroyed** (it goes nowhere). Then a `nextInt(100) <= 2` roll (3%) makes the traveler run off, with the fee already taken. Otherwise the visitor's saved data, **its inventory included**, is copied into a **new** citizen record with a new id. The mod has to move its own records (relationships, crew history) to the new id. Crew wages follow the same sink pattern as the recruit fee (see wages). |

## When a builder hires a crew

A builder considers a crew when **all** of these hold:

- its current work order is **large**: `getAmountOfResources() ≥ largeBuildResources` (default 1000);
- the **materials are mostly in**: at least 60% of the needed resources are available or on the way. A crew can't
  speed up a builder who is waiting for deliveries, and the colony would be paying people to stand around;
- it has **no crew yet**, and the colony has fewer than `maxCrewsPerColony` active crews;
- there are **candidates** it knows of (below).

It then decides **whether to hire, and how many** (contractor brain, below): `NO_CREW` or `CREW(k)` for k = 1 …
`maxCrew` (default 3). When a crew wraps up, it decides again: keep going, change the crew size, or stop.

### Who can join

| Candidate | Condition | Notes |
|---|---|---|
| **Jobless adult** (Feature 2) | no work building; may be an apprentice | Its career brain gets a new option, `JOIN_CREW`, weighed against its apprenticeship for that day |
| **Traveler** | waiting at the tavern, not yet recruited | Joins if the day's wage meets its asking wage (a tenth of its recruit price, see wages) |

Employed citizens, children and protesters never join.

**The offer goes on the board.** When a job qualifies, the builder announces it in chat and walks to the nearest board
to put up a `[Crew]` sign (a sign of its own if the board is full). For `crewOfferTicks` (default 2400) it collects
volunteers:
- jobless adults in earshot of the announcement, and those who read the sign, each decide with their career brain;
- travelers in earshot, and travelers who wander past the board and read the sign, volunteer if fit and staying.

When the offer closes, the builder decides how many of the volunteers to hire (below), and the sign switches from
`N volunteers` to the crew and its daily wage. It comes down when the contract ends.

The builder picks from the volunteers by a rule: the skills a builder uses (Adaptability, Athletics), affinity with
the builder (Feature 2 relationships), and the volunteer's own preference for the Building & Hauling calling. Its
own apprentices, if any, come first.

## Wages: requested through the request system

The builder pays in items, and it has to **request them** like any other need. Wages are priced with MineColonies'
recruitment items, the same table Feature 2 uses for the price to stay:

- **Each helper's tier (1–9):** its builder skills (mean of Adaptability and Athletics) through the inverted recruit
  formula (tier ≈ √(2 · (level − 15)), at least 1). For a traveler, it's the tier of its own recruit-cost item.
- **One currency per contract:** the crew is paid in one item, so the builder files one request. The tier is the
  crew's mean tier. The item is the one at that tier **the warehouse holds most of** (Feature 1's stock snapshot), so
  the colony can usually pay without bothering the player. If the builder's purse still holds wages left over from
  an earlier crew, it pays in that item first.
- **A day's wage per helper** = `max(1, round(wageShare · 5 · (10 − tier)))`, with `wageShare` = 0.1: a tenth of what
  that person would cost as a recruit. At tier 5, that's 3 items a day.

```
CONTRACT for work order W at Builder's Hut B
 ├─ 1. Offer: post [Crew], announce in chat, collect volunteers
 ├─ 2. Request the first contractDays of wages (default 2):
 │       B.createRequest(builder, Stack(item, dayWage · crew · contractDays))
 ├─ 3. Wages arrive in B → the mod takes them out of B's racks, and out of the game, into the
 │       builder's PURSE (a mod-side count: the items no longer exist, so no courier can carry them off)
 ├─ 4. Each morning: purse holds a day's pay AND the builder isn't stuck on materials?
 │       yes → the crew works today
 │       no  → crew stays home, unpaid (no pay, no work; no materials, no work)
 ├─ 5. Each evening: pay each helper who worked: its day's wage is deducted from the purse and gone
 │       then top the purse up: request another contractDays if it holds < 1 day
 └─ 6. End: work order done, wages unfilled for a full day, or [Call off]
         → crew disbands; the purse is never returned: what's left stays with the builder for its next crew
```

- **The mod never makes items.** Wages come from the warehouse, crafters, or the player, through an ordinary request.
  Feature 1 treats that request like any other: if it reaches the player, it can become a `[Need]` on the board.
- **Wages are an item sink, like MineColonies' recruit fee.** Paid wages leave the game. They never land in anyone's
  inventory, are never returned, and never reach the warehouse. What a helper gets from a paid day is what the pay
  means to it: goodwill and satisfaction for a jobless adult (Feature 2), a lower recruit price for a traveler.
- **The purse** is the builder's money on hand, shown on the `[Crew]` sign and in `/smartnpc crew`. It's never paid
  back into the hut. Leftovers carry over to the builder's next crew, and are lost if the hut is removed or `crews`
  is switched off.

## The crew at work

**New AI state `CREW_SHIFT`**, for citizens (added from `IDLE`, like Feature 2's `APPRENTICE`) and for travelers
(added from `IDLE`, `WANDERING` and `SITTING` on the visitor's state controller):

- During the working day, the helper walks to the build site, stays near the builder's current work position, and
  swings its arm as it works. It never places or breaks blocks itself, and all of MineColonies' build logic
  (materials, order, stages) is unchanged.
- MineColonies' sleep, eating, sickness, fleeing and (for travelers) combat still take priority.
- At dusk, citizens go home. Travelers go **back to the tavern** and sit, idle again, until the next shift, until
  they move on, or until the player recruits them.

**The speed-up.** While the builder is placing or clearing blocks (not waiting for materials), each helper within
~8 blocks of it adds to a crew multiplier:

```
contribution(h) = 0.15 + 0.25 · builderSkill(h)/50 + 0.05 · (affinity(h, builder) − 0.5)
multiplier      = min(maxCrewSpeedup, 1 + Σ contribution)            maxCrewSpeedup default 2.0
```

The builder's per-block delay and mining time are divided by the multiplier. A crew of three average hands roughly
doubles the pace, while one unskilled helper adds about 15%. Two small **mixins on `EntityAIStructureBuilder`** do
this, and they touch no other worker:

- `getPlaceSpeedLevel()`: returns a higher effective level, so `structureStep`'s delay shrinks by exactly the multiplier;
- `getBlockMiningTime(...)`: returns the time divided by the multiplier.

Both also add up the **ticks saved** (`delay · (1 − 1/multiplier)`), which becomes the contractor brain's reward.
There is no way to change the builder's speed without a mixin. These two join Feature 2's hiring hook in the mod's
mixin config.

**What helpers get besides pay:**
- **Jobless adults:** a crew day counts as **practice** in the builder trade, through Feature 2's independent XP
  (MineColonies' experience rules, builder skills). It feeds the helper's preference network: the Building & Hauling
  calling, affinity with the builder and crew, and goodwill from being paid. A crew day also resets the
  `unemployment` day count, like a day of apprenticeship. Someone who loves the work may go on to apprentice with the
  builder.
- **Travelers:** no XP (they aren't colonists yet). A traveler who was paid and got on with the builder grows fond of
  the colony: each paid day lowers its recruit price by `crewRecruitDiscount` (10%, never below one item) through
  `setRecruitCosts`. If the player recruits it, its relationships carry over to the new citizen record.

## Contractor brain

Hiring is a judgement call: speed against cost, and against what this player is willing to pay. So it gets its own
small network, like the other decisions: candidates scored as `heuristic(x) + net(x)`, softmax with the builder's
personality temperature, a decision ledger, delayed rewards, replay.
`Brain.CREW = new Spec("contractor", CrewFeatures.VERSION, {CrewFeatures.SIZE, 16, 8, 1})`.

**Options:** `NO_CREW`, `CREW(k)` for k = 1 … `maxCrew`, using the best k volunteers.

**Inputs, per option:**
- **Option**: crew size k (none, 1, 2, 3)
- **Builder**: personality, Adaptability level
- **Job**: resources remaining (log), share of materials in or on the way, work order type (new, upgrade, repair, removal), other work orders waiting at this hut
- **Crew**: summed contribution of the k chosen, share who are travelers, mean affinity with the builder
- **Cost**: total wage per day (items × tier weight), wage items in the warehouse, share of this colony's past wage requests that were filled rather than cancelled
- **Colony**: share of adults jobless (a crew also gives idle hands something to do)

The heuristic prior weighs estimated ticks saved against wage cost. It favours hiring when materials are ready and
there are idle hands, and shrinks the crew when wages have gone unpaid before.

**Feedback → reward** (a contract decision closes when the contract ends):

| Source | Signal | Reward (default, configurable) |
|---|---|---|
| **Outcome** (`OUTCOME`) | ticks saved, relative to the work order's size | up to +1.0 |
| | wages paid | −0.05 per tier-weighted helper-day |
| | wage request cancelled, or unfilled for a full day | −0.8 |
| | crew sent home because materials ran short | −0.1 per day |
| | a helper unpaid at day's end (purse ran dry) | −0.3 |
| **Player** (`PLAYER`) | `[Good] [Bad]` on the crew announcement | +1.5 / −1.5 |
| | `[Call off]` | −2.0 |
| **Other NPCs** (`NPC`) | the helpers' mean felt satisfaction on crew days (Feature 2) | ±0.3 |
| | a traveler from the crew was later recruited | +0.3 |

## Communication

```
<Bob [Builder's Hut]> The Town Hall is a big job. I'm hiring three hands at 3 Bread a day. [Good] [Bad] [Call off]
<Tom [—]> I'll lend a hand, Bob.
<Ilse [Traveler]> Bread is bread. I'll help until I move on.
<Bob [Builder's Hut]> I've asked for the crew's wages: 18 Bread.
<Bob [Builder's Hut]> Good work today. Here's your pay.
<Bob [Builder's Hut]> No wages came in, so I can't keep the crew on. Back to working alone.
```

```
[Crew]
Bob, Town Hall
2 of 3 hands
3 Bread/day
```

The `[Crew]` sign follows the board's protocol and slot priority, alongside `[Hiring]`. Right-clicking it shows the
contract: volunteers, the purse, days paid, ticks saved so far, and the buttons.
`/smartnpc crew [colony]` lists active contracts. The contractor brain gets the same `describe / reset / export` as
the others.

## Guardrails

- **Wages only through the request system.** No wages, no work. The mod never creates items.
- **The crew never touches the structure.** Only the builder places and breaks blocks, so build order, materials and
  MineColonies' rules are untouched. The crew changes only how fast the builder goes, at most `maxCrewSpeedup`.
- **No crew while materials are short.** Not at hiring time, and not on a morning when the builder is stuck.
- **`[Call off]`** cancels the open wage request and sends the crew home. The purse isn't returned; it waits for the
  builder's next crew.
- Travelers' stay timer (saturation) runs as usual: working doesn't make them stay longer or leave sooner.

## Config (`[crews]`)

| Key | Default | Meaning |
|---|---|---|
| `crews` | `true` | master switch |
| `travelersMayWork` | `true` | travelers can join crews |
| `largeBuildResources` | 1000 | smallest work order (total resources) a builder will hire for |
| `maxCrew` | 3 | helpers per builder |
| `maxCrewsPerColony` | 2 | |
| `maxCrewSpeedup` | 2.0 | cap on the crew multiplier |
| `contractDays` | 2 | days of wages requested at a time |
| `wageShare` | 0.1 | a day's wage as a share of the helper's recruit price |
| `crewRecruitDiscount` | 0.1 | recruit price reduction per paid crew day, for travelers |

## Saved data

In `SmartNpcData`:
- `crewBrain`
- `crews`: builder hut → `CrewContract`:
  - work order id and helpers (citizen or visitor id, joined when)
  - wage item, per-day wage, open request token
  - days worked, items paid, ticks saved
  - state (`OFFERED / WAITING_FOR_WAGES / WORKING / ENDED`) and the decision id
- `purses`: builder hut → wage item and count on hand. A purse outlives contracts, is never returned, and is
  dropped when the hut is removed.

## Build order

1. **Pure Java:** `CrewFeatures` (encode and heuristic), the wage pricing, and the crew multiplier, with unit tests.
2. **Mixins:** the two builder hooks, with the multiplier fixed by a debug command, so the speed-up can be measured
   in-game before anything else exists.
3. **Contracts:** the wage request, the purse, daily pay, and the `[Crew]` sign. Jobless adults only.
4. **Travelers:** visitor AI transitions, back to the tavern at dusk, recruit discount, carrying their records over on
   recruitment.
5. **Contractor brain:** the decision, rewards, and feedback buttons.

## Later

- **Runners:** helpers carry materials from the hut to the site, cutting the builder's walks.
- Crews for other big jobs: the miner's shaft, the quarry.
- A builder's reputation: helpers who were paid well and on time volunteer sooner next time.

## Decisions

- **Decided:** builders can pay unemployed citizens to help on larger building projects, like a general contractor,
  to speed up builds. *(feature request)*
- **Decided:** the builder must request the items it pays with. *(feature request)*
- **Decided:** travelers can be paid to help build, then go back to idling at the tavern. *(feature request)*
- **Assumed (revisit):** "help" means a speed multiplier on the builder (two builder-only mixins). Helpers don't
  place blocks themselves, because MineColonies has no notion of two workers on one work order.
- **Assumed (revisit):** wages are priced from MineColonies' recruitment items (a tenth of a recruit's price per
  day), paid in one currency per contract, preferring what the warehouse already holds.
- **Decided:** wages are an item sink, like the recruit fee and the payment to stay. They're destroyed when paid,
  never returned, and never sent to the warehouse. *(follow-up)*
- **Assumed (revisit):** wages are requested `contractDays` ahead and taken out of the game into a mod-side purse on
  delivery. Each evening's pay is deducted from the purse, and leftovers carry over to the builder's next crew.
- **Assumed (revisit):** "large" means at least 1000 resources in the work order, and builders hire only once 60% of
  the materials are in or on the way.
- **Assumed (revisit):** the hiring decision is learned (contractor brain). Who gets picked from the volunteers is a rule.
- **Assumed (revisit):** travelers get no XP but grow cheaper to recruit after paid crew days.
