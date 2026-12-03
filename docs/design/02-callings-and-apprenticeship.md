# Feature 2: Callings and Apprenticeship

Targets: Minecraft 1.21.1, NeoForge 21.1.243, MineColonies 1.1.1300-1.21.1 (same as Feature 1).

## The gap

A colony with more beds than job slots keeps producing adults with nothing to do:

1. **Births follow beds, not jobs.** `ReproductionManager.trySpawnChild()` spawns a child whenever
   `currentCitizenCount < maxCitizens` and some house has a spare bed. It never looks at open jobs.
2. **Jobless adults stand still.** `CitizenExperienceHandler.addExperience` returns early when the citizen has no
   work building, so a jobless adult never gains a skill level. They wander, get the `unemployment` happiness
   penalty, and complain after 7 and 14 days.
3. **Hiring ignores the person.** Auto-hire (`WorkerBuildingModule.onColonyTick`, every 500 ticks) gives a free slot
   to `CitizenManager.getJoblessCitizen()`, which is simply **the first jobless adult in the citizen map**. Skills,
   family and preference play no part.
4. **Nobody ever reconsiders.** A citizen stays in the first job it was given until the player moves it.

This feature gives every citizen **its own preference network**: a small neural network with its own weights,
shaped by its personality, mood, innate enjoyments, relationships and experiences, which decides what it likes. It
lets jobless adults **apprentice** under a working colonist (their parent first). There they build that trade's
skills on their own while they find out whether they like it. Openings are filled by **fit** instead of list order.
Citizens stuck in the wrong job **complain, seek a transfer, and, as a last resort, give notice**. The player can
then pay them to stay, the way a traveler is paid to join.

It does not create jobs. A colony with far more beds than huts still has idle adults; they just learn and grumble
in useful ways. (Births can already be switched off at the Town Hall: setting `kidspawn`.)

## Verified MineColonies hooks (from the 1.1.1300 sources)

| Need | API |
|---|---|
| Family links | `ICitizenData.getChildren()` / `getSiblings()` (citizen ids), `getPartner()`. `getParents()` returns **names only** (`Tuple<String,String>`), so a citizen's parents are found by searching for citizens whose `getChildren()` contains its id. Children of recruits can have no parents at all. |
| Skill inheritance at birth | `CitizenSkillHandler.init(colony, firstParent, secondParent, rand)`: 25–49 bonus levels spread over the 11 skills in proportion to the parents' combined levels (random citizens stand in for missing parents) |
| Growing up | `EntityAICitizenChild` calls `setIsChild(false)` after about an hour of active time. There is no bus event for it, so the mod notices the change on its scan. |
| Jobs and their skills | `WorkerBuildingModule`: `getJobEntry()`, `getPrimarySkill()`, `getSecondarySkill()`, `isFull()`, `getAssignedCitizen()`, `assignCitizen(c)`, `removeCitizen(c)`, `getHiringMode()` / `setHiringMode(mode)` (from `IAssignsCitizen`) |
| May this hut auto-hire? | `BuildingUtils.canAutoHire(building, hiringMode, jobEntry)`: `AUTO`, or `DEFAULT` with the Town Hall's `autohiring` setting on, and the job allowed in this colony |
| Auto-hire itself | `WorkerBuildingModule.onColonyTick` → `if (!isFull() && canAutoHire) assignCitizen(citizenManager.getJoblessCitizen())`, run from `Colony.worldTickSlow` every 500 ticks |
| Job change notices | `IMinecoloniesAPI.getInstance().getEventBus().subscribe(...)`: `CitizenJobChangedModEvent` (citizen + previous job), `CitizenAddedModEvent`, `CitizenDiedModEvent`, `CitizenRemovedModEvent`, `BuildingConstructionModEvent` |
| Work XP rules | `CitizenExperienceHandler.addExperience(xp)` applies the modifiers (work and home building level, Intelligence, saturation, `LEVELING` research), then splits the XP: all of it to the primary skill, half to the secondary, plus `PRIMARY_DEPENDENCY_SHARE` (10%) / `SECONDARY_DEPENDENCY_SHARE` (5%) added to each skill's complement and **removed** from its adverse skill (both constants are public). It returns early when the citizen has no work building. |
| Skill levels and caps | `ICitizenSkillHandler.addXpToSkill` / `removeXpFromSkill` do the level-ups and enforce MineColonies' caps: (home level + 1) × 10 until the home is maxed, 99 overall |
| Unemployment penalty | Happiness modifier `unemployment` (weight 2.0): factor 0.5 while `getWorkBuilding() == null`, × 0.75 after 7 days, × 0.5 after 14. It is an `ITimeBasedHappinessModifier` whose `reset()` zeroes the day count, and MineColonies' "I need a job" interactions key off the same count. Reached via `getCitizenHappinessHandler().getModifier("unemployment")`. |
| Mood | `getCitizenHappinessHandler().getHappiness(colony, citizen)`, read the same way Feature 1's grievance brain does |
| Is the work actually happening? | `ICitizenData.getJobStatus()` → `IDLE` / `WORKING` / `STUCK`; `isIdleAtJob()` |
| Recruit prices | Datapack folder `colony/recruitment_items`: entries of `item` + `rarity` (1–9). Count = 5 × (10 − rarity); recruit skill level = 15 + rarity²/2 (`RecruitmentItemsListener`). Payment: `InventoryUtils.attemptReduceStackInItemHandler` on the player's inventory, free in creative (`RecruitmentInteraction.onServerResponseTriggered`). |
| Citizen interaction window | `ICivilianData.triggerInteraction(handler)`. Handler types live in MineColonies' registry `minecolonies:interactionresponsehandlers`, which an addon can register into with its own `DeferredRegister`. `RecruitmentInteraction` is the model for an offer with an item cost. |
| Raids | `colony.getRaiderManager().isRaided()` |
| Extra AI state | `EntityCitizen.getCitizenAI().addTransition(new AITarget<>(...))`, as `VisitService` already does |
| Existing skill-builders | Library `student` (Intelligence, 2 × level slots), School `pupil` (children), `combattraining` / `archertraining` (guard trainees). These are real jobs; apprenticeship is for adults with **no** job. |

## Who a citizen is: innate makeup

Every citizen has three innate traits. All of them are stored data, and the citizen does not know them exactly:

- **Personality** (existing, from Feature 1): curiosity, diligence, helpfulness, conservatism.
- **Baseline mood** in [0, 1]: some people are just sunnier. It colours every day's satisfaction and is the
  reference for "how today feels".
- **Enjoyments**: how much it would love each of nine callings, in [0, 1]. This is the ground truth that experience
  slowly reveals.

| Calling | MineColonies job ids |
|---|---|
| Fields | `farmer`, `planter`, `florist`, `beekeeper`, `composter` |
| Herds | `cowboy`, `shepherd`, `swineherder`, `chickenherder`, `rabbitherder` |
| Wilds | `lumberjack`, `fisherman`, `netherworker` |
| Stone & Ore | `miner`, `quarrier`, `crusher`, `sifter`, `smelter`, `stonesmeltery`, `concretemixer` |
| Workshop | `sawmill`, `stonemason`, `blacksmith`, `fletcher`, `mechanic`, `glassblower`, `dyer` |
| Kitchen | `cook`, `cookassistant`, `chef`, `baker` |
| Lore | `researcher`, `teacher`, `enchanter`, `alchemist`, `healer`, `undertaker` |
| Guard | `knight`, `ranger`, `druid`, `combattraining`, `archertraining` |
| Building & Hauling | `builder`, `deliveryman` |
| *(no calling)* | `student`, `pupil`: training, not a trade |

The table is a datapack file (`data/smarternpc/callings/default.json`) so modpacks can remap jobs. Jobs it doesn't
list (addons) get a calling from their primary skill, using a fallback table in the same file.

**Founders** (recruits, starting citizens, adults that existed before the mod was added) draw baseline mood and
enjoyments from their UUID, like `Personality`. Enjoyments are a low base for every calling plus one strong calling,
sometimes a second.

**Children inherit** baseline mood and enjoyments: `½ · mean(parents') + ½ · own draw`. A missing parent's share
goes to the child's own draw. The mod finds the parents through `getChildren()` the first time it sees the child,
and saves the result, because parents die. This makes *taste* run in families, not *jobs*: a fisherman who always
wanted to work wood tends to raise a child who wants to work wood too, and that child is likely to leave the family
trade. A child does **not** inherit its parents' learned network weights. Experience isn't inherited.

## Relationships

A new mod-side record: **affinity** between two citizens of a colony, in [0, 1], where 0.5 means strangers.

- **Seeded by family** from MineColonies (parent, child, sibling, partner): 0.7.
- **Rises** with working days spent together (master and apprentice, co-workers in one hut), faster for similar
  personalities. Also with Feature 1's colonist-to-colonist thanks, and with a master's good verdict on an apprentice.
- **Falls** with a bad verdict, or when someone takes the job you applied for.
- **Drifts** slowly back to its seed without contact. Each citizen keeps at most 16 relationships; the weakest is dropped.

Relationships feed the preference network ("I like working with these people") and a master's willingness to
teach. Later, they can replace Feature 1's stand-in relationship (currently just the requester's helpfulness) in NPC feedback.

## Preferences: each citizen's own network

Each citizen owns a small network (the existing `Mlp`, layers `{22, 8, 1}`, about 200 weights) that predicts **how
much it would enjoy a trade in a given situation**. Its weights are its own. Nothing is shared between citizens,
because the point is to capture how *this* person weighs things. One cares most about the people, another about
being good at the work, another about novelty. A colony-wide network would average them all into one taste.

**Inputs** (things that change from option to option and day to day):

| Group | Inputs |
|---|---|
| Trade | calling (one-hot, 9), as apprentice or as job holder |
| Aptitude | the citizen's primary and secondary skill levels for that job, as a percentile among the colony's adults |
| Relationships | affinity with the master or co-workers at that hut; family working there |
| Experience in this trade | days spent at it (log), novelty `1 / (1 + days/5)`, mean of its last 3 days there (0.5 if none), skill levels gained there, thanks received there, share of the time the work stood idle |
| Mood and feeling valued | today's happiness minus baseline mood (set to 0 when stating preferences), goodwill, being paid to stay (see quitting) |

**Starting weights come from the citizen's makeup.** When the mod first meets a citizen, it fits the fresh network,
in a few hundred deterministic gradient steps, to the citizen's own *prior*. The prior is the satisfaction formula
below, with the citizen's personal coefficients (from its personality and baseline mood) and a **hunch** in place of
its true enjoyments (`enjoyment + noise σ 0.30`). The coefficients get a little noise too (`σ 0.05`). People roughly
know what kind of person they are, but not which trade they'd love. So personality, baseline mood and enjoyments are
literally what the starting weights encode. The fit is seeded from the UUID, so these starting weights can be
re-derived on load instead of saved.

**Experiences train it.** On every working day, an apprentice or worker *feels* a satisfaction for the trade it
actually did:

```
s = clamp01( enjoyment[calling]                                              innate, hidden
           + (0.05 + 0.20·diligence)                  · (aptitude − 0.5)     good at it?
           + (0.05 + 0.25·helpfulness)                · (affinity − 0.5)     the people there
           + (0.20·curiosity − 0.10·conservatism)     · (novelty − 0.5)      new vs. familiar
           − (0.10 + 0.20·diligence)                  · idleShare            days the work stood still
           + 0.05 if family works there
           + 0.10 · goodwill                                                 feeling appreciated
           + 0.20 · (baselineMood − 0.5)                                     temperament
           + 0.10 · (today's happiness − baselineMood)                       how today feels
           + 0.15 · retention bonus (fading)                                 paid to stay
           − 0.05 as an apprentice rather than the job holder
           + noise(σ 0.12) )
```

At dawn, the network trains on that day's inputs and `s`, plus its own replay of its last 16 days: a few small steps,
with L2 pulling toward its **starting weights**, so a citizen changes with experience without losing itself. (`Mlp`'s
L2 currently decays toward zero; it needs a small option to decay toward an anchor instead.) A
citizen's MineColonies Adaptability skill scales its learning rate: adaptable citizens revise their views faster.
Children who watched a parent's trade get that as their first real samples at coming of age, with more noise
(watching isn't doing), and lower if that parent was unhappy in it ("saw what it did to Mum").

**Preferences are stored data.** After training, the network is evaluated with neutral mood for every calling and for
every concrete option the citizen knows of: its current job, each master it could join, each opening it has heard of.
The results are saved in the citizen's record. The citizen's **calling** is its top-rated calling. **Compatibility**
with a job, including a parent's, is the network's rating of that job in that situation. Confidence is how many days
of experience back it. These stored preferences are what the citizen says in chat, what `/smartnpc career` shows,
and what the career brain decides with.

## Apprenticeship

**Who:** an adult with no work building may apprentice under a **master**, a colonist working in a hut with a
`WorkerBuildingModule` (not students, pupils or guards). A master takes at most `maxApprenticesPerMaster` (default 1).
The master's willingness is a rule: helpfulness, affinity with the apprentice, and its own preference for its job. A
miserable master teaches poorly and may say so ("Don't follow me into the mine.").

**Parents first.** At coming of age, a parent who works in a hut is a candidate master, and family affinity and the
family bonus in the prior favour it. The parent doesn't win automatically: an open job the young adult wants, or a
much better-rated trade elsewhere, can come first.

**The day of an apprentice** (new AI state `APPRENTICE`, added from `IDLE` like `BOARD_VISIT`):
- During the colony's working hours, it goes to its master's hut and practises in the work area, beside the master
  when the master is there. MineColonies' own sleep, eating, sickness and fleeing still take priority.
- **Skill: earned on its own, through MineColonies' experience rules.** Every 200 ticks of practice at the hut, the
  apprentice earns `apprenticeXpPerPractice` base XP of its **own**. The amount doesn't depend on what the master
  earns, and the master doesn't have to be present. A master who is asleep, sick or at the board doesn't stop the
  apprentice's practice. That base XP goes through the same steps as MineColonies' `addExperience`:
  - the modifiers, with the hut it trains at in place of a work building, plus its own home, its Intelligence, its
    saturation (no XP while starving) and the colony's `LEVELING` research;
  - the split over the trade's primary and secondary skills, with the complement and adverse shares;
  - `addXpToSkill` / `removeXpFromSkill`, so levels and caps are MineColonies' own.

  MineColonies' method can't be called for the apprentice directly (it exits without a work building). So these
  steps are a short mirror of it that uses its public constants. The default rate is tuned in build step 2 against
  what workers in each trade actually earn per day, so an apprentice always learns slower than someone holding the
  job.
- **Happiness:** at day's end, an apprentice who practised for at least half of the working hours gets its
  `unemployment` modifier `reset()`. It keeps the base 0.5 jobless factor, so a real job is still better, but its
  penalty stops escalating and MineColonies' "I need a job" complaints don't fire.
- It feels a satisfaction sample for the trade, which trains its network. Time beside the master builds affinity.

**Ending:** hired (anywhere), switches master, the master quits, dies or moves, the hut is removed, or the colony
turns `careers` off. Each one triggers a fresh decision.

## Hiring by fit

When a hut that may auto-hire has a free slot, the mod opens a short **hiring window** (`hiringWindowTicks`, default
2400) instead of letting the first jobless adult walk in.

1. **The opening goes on the board.** The hut's remaining worker (or, if the hut is empty, the colonist nearest it)
   walks to the nearest board and puts up a `[Hiring]` sign. That's a free slot, or a sign of its own if the board is
   full. It also tells those in earshot. Everyone else learns of the opening by **reading the sign** (glancing at the
   board in passing, or studying it). The hut's apprentices and passers-by notice it at once. The window's clock starts
   when the sign goes up. In a colony without a board, word of mouth spreads it after half the window instead. The
   sign shows the applicant count and comes down when the slot is filled.
2. **Those who know decide** whether to apply (career brain, `TAKE` vs. what they have now). Discontented workers
   elsewhere can apply too, which moves them and opens *their* slot: a vacancy chain.
3. **The hut picks** among applicants by a rule, not a network (v1):
   `0.4 · the applicant's preference for the job + 0.4 · aptitude + 0.2 · apprenticed in this trade
   + 0.15 · apprenticed at this hut (succession) + 0.1 · holds a player promise`.
4. **Nobody applied?** At the window's end, the jobless adult whose network rates the job highest is hired anyway,
   reluctantly. The colony never loses a worker to this feature, and the pick is still better than list order. A
   reluctant hire may complain later.

**Holding the slot during the window.** MineColonies would fill the slot on its next slow tick. The recommended hook
is one small mixin: a `@Redirect` of the `getJoblessCitizen()` call inside `WorkerBuildingModule.onColonyTick` to
`CareerHiring.pick(building, jobEntry)`. It returns `null` while the window is open (MineColonies simply retries
later), the winner when the window has closed, and vanilla's choice when `careers = off`. The fallback, without
mixins, is to switch the module to `MANUAL` for the window via `setHiringMode` and restore the saved mode afterwards,
including in `SmartNpcRuntime.stopping()`. That works, but the player briefly sees "Manual" in the hut GUI.

**Manual and locked huts are the player's.** The mod never assigns, removes or holds anyone in a `MANUAL` or `LOCKED`
hut. If the player assigns or fires someone in the GUI (a `CitizenJobChangedModEvent` the mod didn't cause), the
mod accepts it, and the citizen gives the job a fair trial (`minTenureDays`) before it can complain.

## Discontent and the calling

A worker whose own network rates its job poorly, while it rates another calling much higher, escalates, in the same
shape as grievances:

```
WORKER, after minTenureDays, reviewed each morning
 ├─ preference[current job] ≥ 0.4, or preference[calling] − preference[current] < 0.2   → content; reset discontent
 └─ otherwise, for discontentDays in a row → the career brain chooses:
      STAY     keep at it (diligent and conservative citizens lean here)
      SEEK     1. grumble to nearby colonists in chat
               2. tell a nearby colony member, with buttons:  [Encourage] [Find me a place] [Not now]
               3. post a [Seeking] sign: name, current job, wanted calling
      TAKE(s)  apply for a known opening (a transfer)
      QUIT     give notice and name a price to stay (below)
```

- **[Encourage]**: goodwill rises. That feeds the satisfaction formula and the network ("I'll give it another go").
- **[Find me a place]**: a promise, as with grievances. The citizen gets priority for openings in its calling.
  If `promiseTicks` passes and it was neither moved nor offered a slot, the promise is broken and the citizen is
  resentful.
- **[Not now]**: goodwill falls and the discontent continues.
- **`[Seeking]` signs:** a worker at the seeking stage walks to the board and puts one up: its name, its job, and the
  calling it wants. The sign comes down when it settles, gives notice, or moves.
- **Swaps:** two workers who each would rather have the other's job both choose `TAKE` for the other's slot. With a
  board, one of them must have read the other's `[Seeking]` sign. The mod swaps them if both huts may auto-hire, announced with
  `[Undo]`. Nobody's hut is left empty.

### Quitting, and paying them to stay

Giving notice is the last resort. It requires `careers = auto`, an auto-hire hut, no raid under way, and either a
**replacement** (an apprentice of this hut, or a jobless adult whose network rates the job ≥ 0.5) or a **broken
promise**. Only a citizen that meets the discontent thresholds above may give notice. The brain chooses *whether* to
quit, but it can't learn to threaten quitting just to get paid.

**The citizen names its price, the way a traveler does at the tavern.** The price is one item stack from MineColonies'
own recruitment list (datapack `colony/recruitment_items`, read with the mod's own reload listener so modpack edits
apply), with a rarity tier from 1 to 9:

- **Base tier: what it's worth.** Take the citizen's skill level in its current job and invert MineColonies' recruit
  formula (recruit level = 15 + tier²/2, so tier ≈ √(2 · (level − 15)), at least 1). A seasoned worker costs what an
  equally skilled recruit would.
- **+1** if it's strongly unhappy (preference gap > 0.4), and **+1** for each earlier time it was paid to stay.
- **−1** if it feels appreciated (goodwill ≥ 0.6).
- **Count** = 5 × (10 − tier), as for recruits: rarer items, fewer of them.

The offer appears the way a traveler's does: a MineColonies **interaction** in the citizen's window (the "!" over its
head) showing the item and count, with **[Pay]** and **[Let them go]**. It's modeled on `RecruitmentInteraction` and
registered in MineColonies' interaction registry under this mod's namespace. When a colony member is nearby, the
citizen also says it in chat:

`<Mara [Mine]> I'm leaving the mine tomorrow, unless it's made worth my while: 25 Emeralds.`

- **[Pay]** takes the items from the player's inventory, as recruiting does (free in creative). The items are
  **destroyed**, exactly like a recruit fee: an item sink. They're never returned (not even if the citizen leaves
  later anyway), never handed to the citizen, and never sent to the warehouse. The citizen stays and signs on for `retentionTicks` (default 5 days). In that time it can't
  give notice again, and a *paid to stay* bonus in its satisfaction fades over the period. Its network sees that
  input, so it learns how much compensation matters to *it*. If it's still unhappy afterwards, it may give notice
  again, and the price is one tier higher. Keeping a mismatched worker becomes an ongoing cost; moving it to its
  calling ends that cost.
- **[Let them go]**, or the notice period (`noticeTicks`, default one day) running out: the citizen is removed via
  `removeCitizen`, becomes jobless, and apprentices in its calling or applies for an opening there. During the
  notice period, a replacement apprentices at the hut (a handover).

Limit: `maxQuitsPerDay` per colony (default 1).

## Learning system (career brain)

Preferences are personal. **Decisions about them** go to one shared network per world, next to the craft-or-acquire
and mass-demand brains, with the same machinery: candidates scored as `heuristic(x) + net(x)`, softmax with
personality temperature, a decision ledger, delayed rewards, replay.
`Brain.CAREER = new Spec("career", CareerFeatures.VERSION, {CareerFeatures.SIZE, 24, 12, 1})`.

**Why shared, when preferences are personal?** A citizen makes only a handful of career moves in its life, too few to
learn a policy from. The shared brain pools every citizen's moves. It learns things like how long to give a trade
before judging, when the family trade is worth trying, whether quitting works out with this player, and how contested
openings are. Each citizen's personal preferences and personality are its inputs, so decisions still differ person
to person.

### Decision points

| Moment | Who decides | Options |
|---|---|---|
| Coming of age, jobless | the new adult | `APPRENTICE(m)` per known master, `TAKE(s)` per known opening, `IDLE` |
| Each morning, after `minTrialDays` | an apprentice or jobless adult | `STAY`, `APPRENTICE(m′)`, `TAKE(s)`, `IDLE` (jobless only) |
| Learns of an opening | jobless adults, apprentices, discontented workers | `TAKE(s)` vs. `STAY` |
| Learns of a builder's crew offer ([Feature 3](03-builder-crews.md)) | jobless adults, apprentices | `JOIN_CREW(c)` vs. `STAY` |
| Discontent (above) | the worker | `STAY`, `SEEK`, `TAKE(s)`, `QUIT` |

### Scorer inputs, per candidate

- **Option**: one-hot `STAY / APPRENTICE / TAKE / SEEK / QUIT / IDLE / JOIN_CREW`
- **Who**: personality, baseline mood
- **Target**: the citizen's stored preference for this option, confidence (days of experience behind it), aptitude, is a parent's trade
- **Master** (apprenticing): affinity, is a parent, skill level in the job's primary skill, current apprentices, the master's preference for its own job
- **Current role**: preference and confidence for it, days in role (log), satisfaction trend (last 3 days vs. overall), switches so far
- **Calling gap**: `preference[calling] − preference[current]`
- **Disruption**: leaving would empty a hut, hut is manual, applicants already competing for the slot, days the slot has been open
- **Feelings**: goodwill, MineColonies happiness, an open player promise, discontent stage, times paid to stay
- **Colony**: share of adults jobless, open slots per jobless adult

The heuristic prior rewards preference and aptitude most. It also adds a family bonus, an exploration bonus for
low-confidence trades scaled by curiosity, and a real-job bonus for `TAKE`. It charges a switching cost for each move,
plus disruption and conservatism penalties for `QUIT`.

### Feedback sources → reward

A career decision closes when its window ends (`careerDecisionTicks`, default 3 MC days) or its outcome is final.

| Source | Signal | Reward (default, configurable) |
|---|---|---|
| **Self** (`SELF`) | mean felt satisfaction in the role the decision led to, over the window | 2 · (s̄ − 0.5), so −1 … +1 |
| **Outcome** (`OUTCOME`) | skill levels gained in the target trade's primary/secondary skills | +0.1 per level, at most +0.5 |
| | an application that got the job | +0.3 |
| | an apprenticeship that ends in a hire into that trade (credited back while open) | +0.8 |
| | `SEEK` that ended with a move into the calling | +0.6 |
| | took a job, then quit or was fired within the window | −0.8 |
| | quit, and the old hut stayed empty for more than a day | −0.5 |
| **Player** (`PLAYER`) | `[Good] [Bad]` on a career announcement (took a job, chose a master, switched) | +1.5 / −1.5 |
| | on a notice: `[Let them go]` / paid them to stay (the player wanted them where they were) | +1.0 / −0.5 |
| | the player reassigns or fires the citizen in the hut GUI, against the mod's placement, within the window | −1.0 |
| **Other NPCs** (`NPC`) | the master's verdict when an apprenticeship ends: progress × the master's helpfulness | ±0.3 |
| | a parent's pride when the child thrives, in any trade | +0.2 |

`[Encourage]`, `[Find me a place]` and `[Not now]` are answers, not ratings. They change goodwill and promises, and
those reach the brain through satisfaction and outcomes. Being paid to stay also reaches it through `SELF`, via the
retention bonus.

## Communication

The channels are the same as in Feature 1: templated chat by speech style, and the Need Board.

```
<Tom [—]> I'll learn the fishing trade from Mum.
<Tom [—]> Three days at the docks and I still dread the smell. I'll try the Sawmill.
<Tom [Sawmill]> I got the Sawmill job! [Good] [Bad]
<Mara [Mine]> Another day underground. I was meant to work with animals.
<Mara [Mine]> I'd be happier at the Shepherd's Hut. [Encourage] [Find me a place] [Not now]
<Mara [Mine]> I'm leaving the mine tomorrow, unless it's made worth my while: 25 Emeralds.
```

New board signs follow the existing protocol and slot priority. They rank below `[Need]`, alongside `[Can Make]`:

```
[Hiring]           [Seeking]
Fisherman's        Mara
Hut, 1 slot        Miner, wants
2 applicants       Herds
```

Right-clicking `[Seeking]` shows the seeker's preferences and how long it has been unhappy, with the same three
buttons. Apprenticeships get no sign. They are visible in the world: the apprentice practises at its master's hut.

**Commands:**
- `/smartnpc career <citizen>`: role, master or apprentices, stored preferences per calling with confidence, the last
  7 days of satisfaction, discontent stage, closest relationships. Add `truth` (ops) to also show the hidden
  enjoyments and baseline mood.
- `/smartnpc career <citizen> reset`: puts that citizen's network back to its starting weights.
- `/smartnpc career openings`: open windows and their applicants.
- The shared career brain gets the same `describe / reset / export` as the other brains.

## Saved data

In `SmartNpcData`:
- `careerBrain`: the shared decision network
- `careers`: citizenKey → `CareerRecord`:
  - makeup: enjoyments[9], baseline mood
  - the personal network: its `Mlp` blob (weights plus Adam state, about 5 KB) and a replay of its last 16 days.
    Its starting weights are re-derived from the UUID-seeded fit, not saved.
  - stored preferences: per calling and per known option, with confidence
  - experience per trade: days, last 3 satisfactions, levels gained, thanks, idle share
  - role (`CHILD / JOBLESS / APPRENTICE / WORKER`), master id, apprenticed since, last 7 satisfaction samples
  - discontent stage and since when, switch count, open promise, paid-to-stay until and times, open decision ids
- `relationships`: "colony:a:b" → affinity, seed, last contact
- `openings`: hut + job → window start, applicants (citizen → decision id), `[Hiring]` sign position, and the saved
  hiring mode if the no-mixin fallback is used

## Config (`[careers]`)

| Key | Default | Meaning |
|---|---|---|
| `careers` | `auto` | `off`: vanilla hiring, nothing else. `advise`: preferences, apprenticeship, hiring by fit and complaints, but never quits or swaps on its own. `auto`: may give notice and swap, within the limits |
| `apprenticeXpPerPractice` | tuned in step 2 | base XP an apprentice earns per 200 ticks of practice, before MineColonies' modifiers |
| `maxApprenticesPerMaster` | 1 | |
| `minTrialDays` | 2 | days an apprentice gives a trade before reconsidering |
| `hiringWindowTicks` | 2400 | how long an opening collects applicants |
| `minTenureDays` | 3 | days in a job before discontent can start |
| `discontentDays` | 3 | days of low satisfaction before a worker acts on it |
| `noticeTicks` | 24000 | notice period before leaving |
| `retentionTicks` | 120000 | how long a citizen who was paid to stay stays signed on |
| `maxQuitsPerDay` | 1 | per colony |
| `careerDecisionTicks` | 72000 | how long a career decision collects feedback |

## Performance

- Personal networks: about 200 weights each. Training at dawn is a few small steps on 17 samples, and evaluating
  preferences is a dozen forward passes. Even 200 citizens add up to well under a millisecond a day. Saved size is
  about 6 KB per citizen, so roughly 1.2 MB for 200 citizens in `smarternpc.dat`.
- Apprentice practice: every 200 ticks per apprentice, a distance check and one XP award.
- Opening scan: in the existing 100-tick colony cycle, a pass over huts with a `WorkerBuildingModule`.
- Career decisions are capped per scan, like craft decisions.

## Build order

Each step can be tested on its own, and steps 1–2 change no gameplay.

1. **Pure Java**, with unit tests:
   - `Callings`, `Makeup` (draw and inherit), `Satisfaction` (the formula);
   - `PreferenceNet`: the starting fit, daily training, the L2 anchor to starting weights;
   - `CareerFeatures` (encode and heuristic), `RetentionPrice`.

   Also two offline simulations. One checks that a personal network's preferences converge toward its citizen's
   true enjoyments within a few in-game weeks. The other compares list-order hiring with hiring by fit, on true
   enjoyment and satisfaction.
2. **Observation only:**
   - `CareerRecord`s, relationships, coming of age;
   - daily satisfaction and network training;
   - the `career` commands;
   - sampling real workers' daily XP per trade, to tune `apprenticeXpPerPractice`.
3. **Apprenticeship:** the AI state, practice XP through MineColonies' rules, the unemployment reset, and the
   coming-of-age decision.
4. **Hiring by fit:** openings, the `[Hiring]` sign, the window, and the mixin (or the fallback).
5. **Discontent:** escalation, `[Seeking]`, swaps, notice, and the paid-to-stay interaction.

## Later

- When many adults stay jobless for days, they hold a grievance council about **work itself** and petition the player
  for more huts, reusing Feature 1's grievance machinery.
- Masters gain something from teaching (goodwill, or affinity that makes them happier at work).
- Children shadow their parents during the day, so the network's first samples come from real days, not just a
  coming-of-age observation.

## Decisions

- **Decided:** each citizen has its own preferences and a compatibility measure against jobs, its parents' jobs
  included. *(feature request)*
- **Decided:** jobless adults apprentice under a master, parents first, build skills while they judge whether they like
  the trade, and switch masters or take an opening they want. *(feature request)*
- **Decided:** citizens feel a calling, complain when stuck in a job they don't like, and may abandon it for a better
  fit. *(feature request)*
- **Decided:** apprentices build skills through MineColonies' experience system (its modifiers, split, levels and
  caps). There is no parallel XP model. *(follow-up)*
- **Decided:** apprentices earn XP on their own, independent of what their master earns. *(follow-up)*
- **Decided:** preferences are stored data, determined by each NPC's **own** neural network with its own weights, not a
  colony-wide one. The network is shaped by the NPC's personality, baseline mood, enjoyments, relationships and
  experiences. *(follow-up)*
- **Decided:** a colonist who is quitting can be kept by paying compensation, priced and paid like a traveler's recruitment.
  *(follow-up)*
- **Decided:** the payment to stay is an item sink, like MineColonies' recruit fee. It's destroyed, never returned,
  and never sent to the warehouse. *(follow-up)*
- **Assumed (revisit):** what to *do* about preferences (apprentice, apply, complain, quit) stays with one shared
  career brain per world, because one citizen makes too few career moves to learn a policy alone. If you want
  decisions per NPC too, the personal network could also score the options. It would learn slowly.
- **Assumed (revisit):** personality, baseline mood and a hunch of the enjoyments shape the network through its
  **starting weights** (a deterministic fit to the citizen's own prior). Relationships, experiences and mood are its
  inputs, and its training data comes from experience. L2 anchors it to its starting weights.
- **Assumed (revisit):** relationships are a new mod-side affinity record seeded by MineColonies' family links.
- **Assumed (revisit):** nine callings grouped from job ids, in a datapack file. Addon jobs map by primary skill.
- **Assumed (revisit):** apprentices are *not* given a MineColonies job slot. MineColonies still sees them as jobless
  (base penalty), but the mod resets the unemployment day count so they don't escalate.
- **Assumed (revisit):** one mixin, the `getJoblessCitizen()` redirect, holds slots during the hiring window. This
  project has no mixins yet. The fallback is a temporary `MANUAL` hiring mode. Apprentice XP needs no mixin.
- **Assumed (revisit):** `careers = auto` by default. Notice needs real discontent and either a replacement or a
  broken promise, and is limited to one per colony per day. Manual and locked huts are never touched.
- **Assumed (revisit):** the price to stay comes from MineColonies' recruitment items. The tier is set by skill
  level, unhappiness, earlier payments and goodwill, and the offer is shown as a MineColonies interaction.
- **Assumed (revisit):** the hut picks among applicants by a fixed rule. A learned hiring decision can come later.
