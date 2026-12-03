# Feature 4: Militia

Targets: Minecraft 1.21.1, NeoForge 21.1.243, MineColonies 1.1.1300-1.21.1 (same as Features 1–3).
Builds on Feature 2 (jobless adults, relationships, practice XP) and Feature 3 (hiring a temporary crew, wages
through the request system).

## The gap

When raiders come, MineColonies sends every citizen who isn't a guard home to hide (`SLEEP`), and the guards fight
alone. The colony's only other help is the Town Hall's **mercenaries**: 3 + one per 10 citizens (at most 9), for 40
minutes, then a 40-minute cooldown. They cost nothing up front, but they pick pockets: they slap citizens and take up
to 5 items from a random inventory slot.

Meanwhile the jobless adults (Feature 2) hide with everyone else, travelers sit in the tavern, and weapons sit in the
warehouse racks.

This feature lets a **guard call up militia** during a raid, the way a builder hires a crew (Feature 3):

- **Jobless adults** volunteer, draw **weapons from the warehouse**, and fight beside the guard. Each weapon handed
  out has a **30% chance of never coming back**: lost to the black market or to someone's personal collection, the
  way weapons handed out in a crisis go missing.
- **Travelers** can be **enlisted as sellswords at a higher price**.
- Everyone who served earns **hazard pay**, which the guard's building requests through the request system after the
  raid.

Lost weapons and hazard pay are **item sinks**, like the recruit fee: destroyed, never returned, never sent to the
warehouse. Anyone killed leaves their belongings the way MineColonies always does.

## Verified MineColonies hooks (from the 1.1.1300 sources)

| Need | API |
|---|---|
| Is there a raid? | `colony.getRaiderManager().isRaided()`: true while any `IColonyRaidEvent` is `PREPARING` or `PROGRESSING` (plus a short "passing through" window) |
| Who is raiding | the colony's `IColonyRaidEvent`s in `colony.getEventManager().getEvents()`, each with `getEntities()` (the raiders) |
| What citizens do in a raid | `CitizenAI.calculateNextState()` returns `SLEEP` for everyone without a guard job (they go home and hide). It is applied by an `EVENT`-priority transition (`decideAiTask`, every 10 ticks) that only acts when its answer **changes**, so a mod state entered during the raid holds until the raid ends. |
| A citizen who is hurt | `EntityCitizen.performMoveAway`: non-guards are forced into `FLEE` (a one-time event transition), run ~15 blocks, and call nearby guards for help |
| Combat logic to reuse (citizens) | `AttackMoveAI<T extends Mob & IThreatTableEntity>`: MineColonies' shared attack-move AI, used by its guards (`KnightCombatAI`, `RangerCombatAI`, `DruidCombatAI`) **and** its raiders (`RaiderMeleeAI`, `RaiderRangedAI`). `EntityCitizen` implements `IThreatTableEntity`. Its transitions only run in `CombatAIStates.NO_TARGET` / `ATTACKING`, so it is dormant until a citizen is put into those states. |
| Weapon damage (citizens) | `KnightCombatAI.getAttackDamage()`: the held weapon's attack damage, enchantments, and the `MELEE_DAMAGE` research |
| How travelers fight | `EntityAIVisitor`: when the visitor has a target (`getTarget()`), it enters `COMBAT` and `doFight` walks up and deals a **flat 10 damage** per hit, whatever it's holding. A fight times out after 30 s without a target. `VisitorCitizen` is **not** an `IThreatTableEntity`, so `AttackMoveAI` can't drive it. |
| A traveler who is hurt | `VisitorCitizen.hurt`: no fleeing. Every other traveler at the same tavern that isn't already fighting takes the attacker as its target. |
| A citizen's death | `EntityCitizen.die`: inside the colony, `GraveManager.createCitizenGrave` puts the inventory in a **grave** (for the undertaker); outside it, the inventory drops. Non-guards are mourned. In a raid, `RaidManager.onLostCitizen` counts **2** lost citizens for a non-guard (1 for a guard). |
| A traveler's death | `VisitorCitizen.die` / `dropEquipment`: **no grave**, the inventory drops where it fell. Removed from the tavern, which then gets **no new visitors for 30,000–35,000 ticks**. Not counted in the raid's lost citizens. |
| Raid losses | Above 50% of max citizens lost, the raid ends at once. Between raids, a high loss share lowers raid difficulty and delays the next raid; a low one raises difficulty. |
| Weapons in the warehouse | `AbstractTileEntityWareHouse.getMatchingItemStacksInWarehouse(predicate)` → (stack, rack position); the rack's item handler to take one out; `IBuilding.getHandlers()` + `InventoryUtils.addItemStackToItemHandler` to put it back |
| Requesting hazard pay | `IBuilding.createRequest(guardCitizen, new Stack(item, count, minCount), async)` (as Feature 3's wages) |
| Travelers' prices | `IVisitorData.getRecruitCost()` / `setRecruitCosts(stack)`; tiers from the `colony/recruitment_items` datapack (Feature 2) |
| Mercenaries (for comparison) | `EntityMercenary`: lifetime 40 min, `IColony.usedMercenaries()` cooldown, `doPush` steals up to 5 items from a citizen it bumps into |

## The muster

**When:** the moment `isRaided()` turns true. Raiders usually gather first (`PREPARING`), which gives militia time to
arm.

**Who calls:** each guard (knight, ranger, druid; not trainees) decides **how many jobless adults and how many
travelers** to call up (captain brain, below), up to `maxMilitiaPerGuard` (default 2) in all.

**Jobless adults** (Feature 2's `JOBLESS` and `APPRENTICE`) whose home is within `musterRange` (default 64 blocks)
of the guard's post. Children, the sick and anyone below half health stay home. Whether they volunteer is a rule,
because a raid doesn't wait for a deliberation:

```
willingness = 0.35 · helpfulness + 0.25 · (1 − conservatism) + 0.20 · affinity(guard)
            + 0.20 · (raiders near its own home) + 0.10 · goodwill
volunteers if willingness ≥ 0.5; the guard takes the best fighters (the skills of its own job)
```

Each one needs a weapon from the warehouse. **No weapon, no jobless militia**, and nobody goes out unarmed. They are
also capped at `maxMilitiaShare` of the colony's jobless adults (default 50%).

**Travelers** at a tavern within `musterRange` of the guard's post. They're sellswords: a traveler **enlists for
pay**, at a higher rate than a jobless adult (see hazard pay). It enlists whenever the guard offers its price, unless
it's hurt or about to move on (saturation below a quarter). Travelers don't draw warehouse weapons:
MineColonies' traveler combat deals the same flat 10 damage whatever they hold, so a warehouse weapon would only risk
the 30% loss for nothing. They also aren't counted against `maxMilitiaShare`.

**The trade-off the guard weighs:**

| | Jobless adult | Traveler |
|---|---|---|
| Fights with | a warehouse weapon, at 75% of the guard damage formula | MineColonies' traveler combat: flat 10 per hit |
| When hurt | breaks and runs (MineColonies' rule for non-guards), rejoins above 40% health | stands its ground; tavern-mates join in |
| Costs | hazard pay, plus a 30% chance of losing its weapon | higher hazard pay, no weapon |
| If killed | a grave; mourning; counts **2** lost citizens in the raid record | belongings drop; tavern gets no visitors for ~1.5 days; not a raid loss |
| Gains | practice XP, a Guard-calling sample, goodwill (Feature 2) | a cheaper recruit price |

## Arming (jobless adults)

The volunteer walks to the warehouse (the colony's armory for the night) and draws a weapon:

- **Melee:** a sword, or failing that an axe, picking the highest attack damage in stock. Pickaxes, shovels and hoes
  are left alone, though MineColonies would count them as weapons, because the colony's workers need them.
- **Ranged:** a ranger's militia take bows or crossbows if the warehouse has any, otherwise melee. Druids' militia
  take melee weapons (they can't throw potions).

The mod takes the weapon out of the rack, puts it in the volunteer's hand, and records it in the **armory ledger**:
who holds which weapon, an exact copy of the stack (enchantments, damage), and the warehouse it came from.
Withdrawing directly is deliberate. Couriers are hiding too, so the request system can't deliver in the middle of a
raid.

## Fighting

**Jobless adults:** AI states `MILITIA_ARM` (walk to the warehouse, draw a weapon), then `MILITIA_RALLY` (walk to
the guard), then the combat AI.

- **Entering it during a raid:** a citizen in a raid is somewhere inside MineColonies' sleep task, not in one state
  the mod could attach a transition to. So the muster uses an `EVENT`-priority transition, the same mechanism as
  MineColonies' own `decideAiTask`. Once the citizen is in, MineColonies' "go hide" answer stays the same for the
  whole raid, so the militia state holds.
- **Combat:** a `MilitiaCombatAI extends AttackMoveAI<EntityCitizen>`, modeled on `RaiderMeleeAI` / `RaiderRangedAI`
  (which, unlike the guard combat AIs, need no guard job). It is attached to a citizen the first time that citizen is
  mustered, and stays dormant otherwise. Targets are only the raid's raiders, within `militiaLeash` (default 16
  blocks) of the militia's guard. Damage follows `KnightCombatAI.getAttackDamage()` times `militiaDamageFactor`
  (default 0.75): untrained hands. No armor in v1.
- **Wounded militia break and run** (MineColonies' rule for non-guards). Once the flee ends, a militia member above
  40% health rejoins its guard; below that, it goes home for the rest of the raid, still holding its weapon.

**Travelers:** an `ENLISTED` state on the visitor's state controller (added from `IDLE`, `SITTING` and `WANDERING`,
as in Feature 3). The traveler walks to its guard. When a raider comes within `militiaLeash`, the mod sets it as the
traveler's target, and MineColonies' own traveler combat (`COMBAT` → `doFight`) does the fighting. After each fight
the traveler returns to its guard. At stand-down it goes back to the tavern.

**If the guard falls,** its militia join the nearest guard that has room, or go home (or back to the tavern).

## Deaths: belongings go where MineColonies always puts them

- **A jobless militia member** who dies inside the colony gets a **grave**, as usual. Its inventory, **including the
  warehouse weapon**, goes into it for the undertaker, and the weapon doesn't roll the 30% loss. It's also mourned,
  and counts as 2 lost citizens in the raid record. That pushes the colony toward the 50% limit that ends a raid early,
  and it changes how MineColonies scales the next raid.
- **A traveler** gets what MineColonies always gives a traveler: **no grave**, and its belongings drop where it fell.
  The tavern then gets no new visitors for about a day and a half.

The mod doesn't touch either path. It only notes the death in its records.

## Stand-down and the 30% loss

When `isRaided()` turns false, or the player clicks **[Stand down]**, every militia member stands down. Travelers go
back to the tavern; jobless militia hand their weapons back. Each weapon still out rolls once:

- **70% (default): returned.** The stack goes back into the warehouse it came from, exactly as it is now, with
  whatever wear it took in the fight.
- **30% (`weaponLossChance`): lost.** The weapon is **destroyed**, an item sink. It doesn't go to the citizen, isn't
  refunded, and never reaches the warehouse. The citizen says so: `<Tom [—]> Lost my sword in the fighting. Sorry.`

Weapons held by militia who went home wounded roll at stand-down like the rest. If the server stops during a raid,
the militia stand down before the save, as protests already do in `SmartNpcRuntime.stopping()`, and the weapons roll
then.

## Hazard pay

Everyone who served is owed hazard pay, including those sent home wounded. It's priced like crew wages (Feature 3),
from MineColonies' recruitment items, at a higher rate:

- **Each member's tier (1–9):** a jobless adult's from the skills of its guard's job, through the inverted recruit
  formula. A traveler's is the tier of its own recruit-cost item.
- **Each member's pay** = `max(1, round(share · 5 · (10 − tier)))`. The share is `hazardPayShare` (default 0.25) for a
  jobless adult, and `travelerHazardPayShare` (default 0.6) for a traveler: sellswords cost more. Both are per raid
  served.
- **One currency per muster:** paid in the item at the muster's mean tier that the warehouse holds most of, so
  there's one request per guard.

```
STAND-DOWN at guard G's building H
 ├─ 1. Total the pay owed to G's militia
 ├─ 2. H.createRequest(G, Stack(item, total)): warehouse, then crafters, then the player
 │       (a raid can't wait for deliveries, so pay is requested after the raid, not before)
 ├─ 3. It arrives at H → each member is paid at once: the items are destroyed (an item sink, like
 │       the recruit fee), never handed out, never returned, never sent to the warehouse
 └─ 4. Not filled within hazardPayGraceTicks (default one day), or cancelled:
         militia feel cheated: goodwill and affinity with G fall, and fewer volunteer next raid
```

- **What being paid means:** for a jobless adult, goodwill (which feeds Feature 2's satisfaction and preference
  network). For a traveler, a lower recruit price (`militiaRecruitDiscount`, 20% per raid served, through
  `setRecruitCosts`, never below one item). A traveler who moves on before the pay arrives is paid in absentia: the
  debt is settled and the items destroyed when they arrive.
- **The fallen:** a member's hazard pay is still owed, as a death benefit to its family in the colony (partner,
  children, parents). The goodwill goes to them. A traveler or anyone with no family here isn't paid.

## Captain brain

Calling up militia is a judgement call: more fighters against hazard pay, lost weapons, and a real chance of burying a
neighbour. It gets its own network, like the other decisions:
`Brain.MUSTER = new Spec("captain", MusterFeatures.VERSION, {MusterFeatures.SIZE, 16, 8, 1})`.

**Options:** `(jobless j, travelers t)` with j + t ≤ `maxMilitiaPerGuard`, using the best volunteers of each kind.
At the default of 2, that is `(0,0) (1,0) (0,1) (2,0) (1,1) (0,2)`.

**Inputs, per option:**
- **Option**: j and t
- **Guard**: personality, guard type, its combat skill level, health
- **Raid**: raiders alive, raiders within range of this guard's post, guards in the colony, guards near this post
- **Militia**: combat skills of the chosen jobless adults, the damage of the weapons they'd draw, mean affinity with the guard
- **Cost**: total hazard pay (tier-weighted), weapons in stock, warehouse stock of the pay item
- **History**: militia deaths, weapons lost, and hazard pay left unpaid in this colony's past raids
- **Colony**: share of adults jobless, homes near the raid, travelers at the tavern

The heuristic prior favours militia when raiders outnumber nearby guards. It prefers jobless adults when the
weapons are good and the volunteers capable. It prefers travelers when the weapons are poor and the stakes high,
because they fight harder and don't run. It holds back when hazard pay has gone unpaid before.

**Feedback → reward** (a muster decision closes when its hazard pay is settled, or the grace period ends):

| Source | Signal | Reward (default, configurable) |
|---|---|---|
| **Outcome** (`OUTCOME`) | raiders killed by this guard's militia | +0.2 each, up to +1.0 |
| | the colony's lost citizens this raid, against the last raid (MineColonies' own count) | ±0.5 |
| | a jobless militia member killed | −1.5 each |
| | a traveler killed (the tavern empties for a day and a half) | −0.7 each |
| | a militia member sent home wounded | −0.1 each |
| | a weapon lost in the 30% roll | −0.1 each |
| | hazard pay | −0.05 per tier-weighted share |
| | hazard pay cancelled, or unfilled past the grace period | −0.8 |
| **Player** (`PLAYER`) | `[Good] [Bad]` on the muster announcement | +1.5 / −1.5 |
| | `[Stand down]` | −2.0 |
| **Other NPCs** (`NPC`) | the jobless militia's mean felt satisfaction (Feature 2) | ±0.3 |
| | a traveler from the muster was later recruited | +0.3 |

## Communication

```
<Sir Aldo [Guard Tower]> Raiders at the east gate! I need a volunteer, and I'll pay a sword-arm from the tavern. [Good] [Bad] [Stand down]
<Tom [—]> I'll stand with you, Sir Aldo.
<Ilse [Traveler]> For 15 Bread, I'm yours till dawn.
<Sir Aldo [Guard Tower]> Stand down. Well fought. Weapons back to the warehouse; I've asked for your pay: 21 Bread.
<Tom [—]> Lost my sword in the fighting. Sorry.
<Sir Aldo [Guard Tower]> Your pay is in. Thank you both.
```

No board sign: a raid moves faster than anyone could post one. `/smartnpc militia [colony]` shows the current
muster, the armory ledger, hazard pay owed, and the record of past raids. The captain brain gets the same
`describe / reset / export` as the others.

## Guardrails

- **Weapons only from the warehouse**, and only swords, axes, bows and crossbows. Never from a guard's own kit or a
  worker's tools.
- **Nobody goes out unarmed** (jobless adults), nobody under half health is called, and travelers only enlist when
  they're fit and staying.
- **The ledger is exact:** every weapon taken out is either returned as the same stack, destroyed by the 30% roll,
  or in a dead citizen's grave.
- **Hazard pay only through the request system.** The mod never makes items, and paid items are destroyed.
- **[Stand down]** ends the muster at once. Weapons roll and go back, and hazard pay is still owed for the time served.
- **No mixins.** Everything uses AI transitions, a subclass of MineColonies' combat AI, its traveler combat, and
  public warehouse and request methods.

## Config (`[militia]`)

| Key | Default | Meaning |
|---|---|---|
| `militia` | `true` | master switch |
| `travelersMayEnlist` | `true` | |
| `maxMilitiaPerGuard` | 2 | jobless adults and travelers together |
| `maxMilitiaShare` | 0.5 | most of the colony's jobless adults who can be under arms at once |
| `musterRange` | 64 | volunteers' homes (or the tavern) must be this close to the guard's post |
| `militiaLeash` | 16 | how far militia go from their guard to fight |
| `militiaDamageFactor` | 0.75 | share of the guard damage formula an untrained hand deals |
| `weaponLossChance` | 0.30 | chance each weapon is lost (destroyed) at stand-down |
| `hazardPayShare` | 0.25 | a jobless adult's hazard pay per raid, as a share of its recruit price |
| `travelerHazardPayShare` | 0.6 | a traveler's hazard pay per raid, as a share of its recruit price |
| `hazardPayGraceTicks` | 24000 | how long hazard pay may take to arrive before the militia feel cheated |
| `militiaRecruitDiscount` | 0.2 | recruit price reduction per paid raid, for travelers |

## Saved data

In `SmartNpcData`:
- `musterBrain`
- `musters`: colony → the current muster:
  - guard → militia (citizen or visitor ids) and decision id
  - the **armory ledger**: citizen → weapon stack copy, source warehouse
  - raiders killed, deaths, flights
- `hazardPay`: guard building → pay owed (member → count, or a family for the fallen), pay item, request token, due by
- `militiaRecord`: colony → past raids: militia called, deaths, weapons lost, pay unpaid (inputs for the captain brain)

## Build order

1. **Pure Java:** `MusterFeatures` (encode and heuristic), willingness, the weapon picker, the loss roll and hazard
   pay pricing, with unit tests.
2. **Armory:** withdrawal, return, the 30% roll and the ledger, driven by a debug command outside of raids.
3. **AI:** the muster transition, arm, rally, `MilitiaCombatAI`, rejoin after flee, enlisted travelers, and
   stand-down. Tested with MineColonies' own `/mc colony raid <colonyId> now` in a test colony.
4. **Hazard pay:** the request at stand-down, paying out, the grace period and death benefits.
5. **Captain brain:** the decision, rewards and buttons. Practice XP and preference samples via Feature 2.

## Later

- **Armor** from the warehouse, with the same ledger and loss roll.
- **Walking weapons back** to the warehouse the next morning, instead of handing them in at stand-down.
- **Drills:** guards train interested jobless adults on quiet days (a better `militiaDamageFactor` for the trained).

## Decisions

- **Decided:** during raids, guards can temporarily hire help, the way builders hire crews. *(feature request)*
- **Decided:** the jobless militia are armed with weapons withdrawn from the warehouse. After the raid each weapon has
  a 30% chance of being destroyed (lost to the black market or personal collections); the rest go back.
  *(feature request)*
- **Decided:** everyone who supports the guards is paid **hazard pay**, requested through the request system. It's an
  item sink, like all NPC payments: destroyed, never returned, never sent to the warehouse. *(follow-up)*
- **Decided:** jobless adults serve, and travelers can be enlisted at a higher cost. *(follow-up)*
- **Decided:** on death, belongings go where MineColonies always puts them: a citizen's go to its grave (the weapon
  included, with no loss roll). *(follow-up)*
- **Assumed (revisit):** for travelers, "as usual" means MineColonies' traveler rule: no grave, belongings dropped
  where they fell. A traveler can't get a grave without the mod making one, and MineColonies' undertaker can revive
  citizens from graves, which would be odd for a traveler.
- **Assumed (revisit):** travelers don't draw warehouse weapons, because MineColonies' traveler combat ignores what
  they hold.
- **Assumed (revisit):** hazard pay is requested after the raid, priced at 0.25 (jobless) / 0.6 (traveler) of a
  recruit's price per raid. The fallen's pay goes to their family as a death benefit.
- **Assumed (revisit):** volunteering is a rule. The mix of jobless adults and travelers is learned (captain brain).
- **Assumed (revisit):** jobless militia fight with a subclass of MineColonies' combat AI at 75% of guard damage,
  with no armor, flee when hurt as MineColonies makes every non-guard do, and rejoin above 40% health.
