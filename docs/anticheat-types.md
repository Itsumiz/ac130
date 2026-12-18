# Minecraft Anticheat — Every Type, How Each Check Works, and Where ac130 Fits

*Reference document for Kaity, written 2026-12-18 alongside the ac130 (ItsuGuard) build.
Sources are cited inline; the full research report is at
`~/workspace/research_notes/minecraft-anticheat-20261218-0814/report.md`.
Closed-source internals (Vulcan, Matrix, Polar, Intave) are vendor/community claims, not verified fact.*

---

## 0. The one-page version

Minecraft Java is **client-authoritative for movement**: every tick (50 ms, 20 TPS) the client
computes its own position, rotation and `onGround` flag and tells the server. Vanilla mostly
believes it. Every anticheat ever made is a different answer to one question: *how do you catch a
client that lies, without banning a legit player whose packets are just late?*

There are really only a few families of answer, and they stack:

| Family | Idea in one line | Catches | Blind spot |
|---|---|---|---|
| Threshold / heuristic (legacy) | "Nobody moves faster than X, nobody clicks faster than Y" | Blatant cheats | Ghost cheats tuned under the ceiling; legit edge cases over it |
| Packet-level | Read the raw protocol stream, in order, both directions | Packet order, timer, bad packets, exact timing | Needs physics knowledge to judge movement |
| Movement simulation / prediction | Re-run vanilla physics server-side, enumerate every legal input, measure offset to the closest legal outcome | Any physics-breaking cheat, even 0.01% speed | Huge engineering cost; says nothing about aim/clicks |
| Transaction / ping sync | Sandwich state changes with ping/pong so you know the exact tick the client saw them | Removes lag as an excuse *and* as a false-positive source | Cheats try to delay/spoof the pongs (disablers) |
| Rewound combat checks | Rewind the victim to where the attacker saw them, raytrace eye→hitbox | Reach, hitbox, through-wall hits at 3.01 blocks | Backtrack/fakelag abuse of the rewind window |
| Statistical | Distributions over time: click intervals, rotation deltas, reaction times | Autoclicker, aim assist, triggerbot — cheats that break no physics | Never proof on its own; needs long windows |
| ML-based | Train a model on labelled legit vs cheat windows | Same as statistical, subtler patterns | Data hunger, drift, opacity, false positives on unusual legit players |
| Cloud / hybrid | Ship features to a vendor cloud for scoring | Scale, hidden models, shared cheat data | Dependency, privacy, cost, latency |
| Client-side mods | Required/verified client (Lunar, Badlion) attests itself | Whole cheat clients, if the attestation holds | Excludes vanilla/Fabric players; attestation can be spoofed |
| Mitigation (setback/cancel) | Don't punish, just make the cheat not work | Instant protection, no ban needed | Rubber-banding if your state is wrong |
| Replay / evidence | Record everything, let staff (or a model) judge after | Appeals, ban waves, training data | Cheater ruins the match first |

Modern state of the art (GrimAC and friends) is: **packet interception on Netty threads +
transaction sync + movement simulation + rewound raytrace**, with a statistical/ML layer on top
for aim and clicks, because those break no physics and simulation can't see them
([Matrix, history of Minecraft anticheats](https://matrix.rip/blog/history-of-minecraft-anticheats)).

ac130 deliberately does **not** reimplement Grim. It is the layer Grim doesn't have:
packet-order, combat automation, crystal/anchor-specific, inventory automation and
aim/click statistics, alert-first. Section 9 covers exactly what it does and doesn't do.

---

## 1. Why Minecraft is hard to anticheat

Three structural facts drive everything:

1. **The client owns movement.** The server receives "I am now at (x, y, z), looking this way,
   onGround=true" 20 times a second. Flip `onGround` to true every packet and fall damage
   disappears (classic NoFall). Vanilla only intervenes on egregious "moved too quickly/wrongly".
2. **Latency is real and variable.** A 150 ms player generates several movement ticks before
   seeing the knockback you just sent them. Judge them against state they haven't received yet
   and you ban legit players; exempt them blindly for 10 ticks and cheats live in the exemption.
3. **Legit high-level play looks automated.** Crystal PvP is sub-tick-feeling place/break loops,
   very high burst CPS, instant inventory swaps, explosion knockback, totem pops every few
   seconds. Any check based on raw CPS, place rate, click rate or vertical velocity *will*
   false-positive on exactly the players a practice server exists for.

The history of anticheats is the history of taking these three facts more seriously:
thresholds (2012) → packets (~2015) → transactions + simulation (~2020s).

---

## 2. The types, in detail

### 2.1 Threshold / heuristic (the legacy generation)

NoCheat and NoCheatPlus (2012) hooked Bukkit events — `PlayerMoveEvent`,
`EntityDamageByEntityEvent`, `BlockBreakEvent` — and compared against hand-tuned ceilings:
max distance per tick, max air ticks, max reach, min break time. Violations accumulated into a
violation level (VL); high VL meant setback or kick.

Structural problems, which is why this generation lost:

- **By event time, the evidence is gone.** Packet timing, packet order and protocol anomalies
  are invisible from Bukkit events.
- **Simplified physics needs an exception per mechanic.** Ice, slime, potions, elytra (1.9),
  swimming/riptide (1.13), powder snow, wind charges… every Mojang addition is a new exemption,
  and every exemption is a bypass window.
- **Open thresholds are a bypass spec.** If the speed cap is public, cheat clients tune to
  cap − ε. A 1–2% speed tweak inside the margin is free forever.

Thresholds still exist inside every modern anticheat as the *last* layer (buffer sizes, alert
VLs), but as the whole design they only catch blatant cheats.

### 2.2 Packet-level

Around 2015 (the 1.8.8 PvP boom) anticheats moved to the raw protocol — first ProtocolLib,
later Netty injection and PacketEvents: AAC, Spartan, Verus, Vulcan, early Matrix; Hypixel's
Watchdog and Badlion's GCheat on the big-server side.

Seeing packets, in order, both directions, unlocks checks that are *invariants*, not thresholds:

- **Packet order.** Vanilla emits packets in a fixed intra-tick sequence. Early killaura attacked
  *after* the movement ("Flying") packet — the famous "Post" check, near-zero false positives,
  because a legit client physically cannot produce that order.
- **Timer balance.** Legit clients send one movement packet per 50 ms. Count them against wall
  time and a 1.05× timer cheat is arithmetic, not opinion.
- **Mouse GCD.** Rotation deltas from a real mouse are integer multiples of a sensitivity quantum
  (see §4.2). Synthetic rotations usually aren't.
- **Outbound state.** You see the velocity, teleport, block-change and entity packets *you sent*,
  so you know what the client could have seen — the raw material for lag compensation.

Rule of thumb for Paper: use Bukkit/Paper events only for coarse semantic state (join/quit,
gamemode, punishment execution). Everything detection-shaped — movement, rotation, attack, swing,
use, place, dig, inventory click, velocity acknowledgement — should come from the packet stream.

**PacketEvents vs ProtocolLib:** PacketEvents gives type-safe wrappers, async Netty handling and
cross-platform support (Paper/Velocity/Bungee/Fabric); ProtocolLib is mature since 2012 with a
huge ecosystem but Bukkit-only and reflection-based. New projects generally pick PacketEvents;
Grim bundles its own packet handling; Vulcan/Matrix require PacketEvents, Spartan requires
ProtocolLib ([comparison](https://counterac.com/compare)). ac130 uses PacketEvents, shaded and
relocated so it can't clash with another plugin's copy.

### 2.3 Movement simulation / prediction (Grim-style)

The current state of the art. Vanilla movement (`travel` / `moveEntityWithHeading`) is
deterministic. So: from the player's last confirmed position and velocity, enumerate every legal
input combination (WASD × sprint × sneak × jump × item-use slowdown × …), apply gravity, drag,
slipperiness and collision against a per-player replica of the world, and you get the *set of
legal next positions*. Flag by the **smallest offset** between where the player says they are and
that set.

Why this wins:

- **It enumerates legal behaviour instead of cheats.** A new cheat module that breaks physics is
  caught without a new pattern. Grim's tagline numbers: 3.01 reach, 1.005 timer, 0.01% speed,
  99.99% antikb ([Grim README](https://github.com/GrimAnticheat/Grim)).
- **Context is exact.** Blue ice, pistons, slime, riptide, cobwebs, 250 ms ping — all just states
  in the simulation, not exemptions. Small offset = buffer it; large/repeated offset = evidence
  with a magnitude.
- **It runs async.** Per-player replicated world (chunks palette-compressed to 16–64 KB each) and
  per-player state mean movement checks run on Netty threads, off the 50 ms main-thread budget,
  scaling to "many hundreds of players" (vendor claim).

The cost is equally real: full world replication per player, version-correct collision boxes
(glass pane shape differs 1.7–1.8 vs 1.9+, waterlogging doesn't exist ≤1.12), latency-compensated
block/inventory state, vehicles from boats to striders, the 0.03-block movement threshold where
clients may skip coordinates… Grim supports 1.8–26.3 and is GPL-3.0, feature-complete at 2.0.
Reimplementing it badly is worse than running it. If you ever build your own, the scope cut that
makes it tractable is **1.21.x-only Paper, no ViaVersion 1.8 physics, no Bedrock** (Grim fully
exempts Geyser players too).

Treat "mathematically impossible to bypass" as marketing for the movement subset. Simulation says
nothing about aim assist, autoclicker, triggerbot, or a crystal aura with legal geometry and
timing — nothing that breaks no physics. That blind spot is exactly where ac130 lives.

### 2.4 Transaction / ping synchronisation

The key invention that makes simulation (and honest velocity checks) possible under lag.

Problem: you send knockback; a 150 ms player moves for several ticks before seeing it. Blind
grace ("exempt 10 ticks after velocity") creates cheat windows. Fix: sandwich the state change
between ordered confirmation packets — `ConfirmTransaction` on 1.8–1.16, dedicated Ping/Pong
after Mojang removed transactions in 1.17. TCP ordering plus the client echoing IDs in sequence
means the server knows the *exact tick* the client acknowledged the velocity/teleport/block
change. No blind exemptions. It also gives true RTT independent of `Player#getPing()`.

Design rules that matter:

- Send a ping every tick (or every few ticks, plus around every state change checks depend on);
  queue (id, send time, state snapshot) and apply latency-compensated state **only when acked**,
  in packet order relative to inbound movement/attack packets.
- **Disablers:** cheats hold, delay or reorder pongs to break sync. Pong out of order, keepalive
  acked while an earlier ping is unacked, or transaction RTT ≫ keepalive RTT over consecutive
  cycles = ping-spoof/disabler signal. Kick on transaction timeout rather than letting state
  freeze forever.
- **Cap compensation.** Don't honour more than ~500–1000 ms of perceived latency for reach.
  Unbounded rewind is itself an exploit (backtrack/fakelag).
- **One transaction owner.** If Grim/Vulcan/Polar already sends pings, stacking your own can
  collide. Hook their API or pick one owner. (ac130 has a config toggle for exactly this.)

### 2.5 Rewound combat checks

Reach is where naive anticheats false-ban the most. An attack packet describes the attacker's
*past*: latency plus entity interpolation (clients interpolate entities over 3 ticks) means an
honest hit on a strafing victim at 150 ms measures past 3.0 blocks if you compare against where
the victim is *now* ([reach/hitbox checks](https://www.sheriffguard.com/blog/reach-and-hitbox-checks)).

Correct method: keep per-tick position history for everyone; rewind the victim to the attacker's
perceived time (transaction-informed, not now − ping); interpolate; then **raytrace** from the
attacker's eye along their look vector into the victim's hitbox and measure to the entry point.
Closest-point distance alone legalises reach; feet/centre distance false-flags. Grim claims
detection at 3.01 blocks; threshold anticheats flag at 3.8–3.99 to avoid falses (NCP: 3.99 with
0.4 hitbox expansion) — and that gap is where ghost reach 3.1 lives rent-free.

Same raytrace plus block occlusion = hit-through-walls detection. Bound the rewind window, or
backtrack cheats (delaying incoming entity updates to hit old positions) turn your compensation
into their cheat.

### 2.6 Statistical checks

For cheats that break no invariant — autoclicker, aim assist, triggerbot — a single tick is
indistinguishable from human. The signal is in the *distribution over time*:

- **Click intervals:** humans are heavy-tailed; a uniform-random autoclicker lives in a bounded
  band (excess kurtosis < 0.5 over 200 intervals at 5+ CPS in one implementation); a metronome
  clicker has coefficient of variation ≤ 0.05 over 48 intervals. Sustained caps (18+ CPS for a
  minute) beat burst caps.
- **Rotation deltas:** GCD/off-grid analysis (§4.2), angular velocity/acceleration distributions,
  overshoot-correction patterns, tracking targets through walls, perfect-aim ratio.
- **Reaction times:** triggerbot fires exactly when the crosshair enters the hitbox, with a
  reaction distribution no human has. Auto-totem refills in 1–2 ticks, every pop, with a fixed
  click sequence.

Statistical checks are **evidence for staff, not proof**. Long windows, buffers, alert/mitigate —
never a solo autoban. Intave itself warns its ClickPatterns check is unstable and not recommended
for banning.

### 2.7 ML-based

Same target as statistical checks, learned instead of hand-tuned. Paladin (2019) recovered mouse
sensitivity via GCD, converted rotations back to mouse counts, and modelled over-time consistency;
autoclicker ML over click timing after static thresholds were beaten by randomised clicks —
detection in hours/days of play, claimed 0% FP (vendor claim, note the timescale)
([imjesse.online](https://imjesse.online/)). Modern examples: Polar, Intave, Matrix cloud models;
windowed scoring like "20-hit / 100-move windows, alert if 90% cheat score in 2 of last 3".

Limits, honestly:

- **Data:** labelled legit (your kits, ping ranges, sensitivities, CPS styles, clients) *and*
  cheat (multiple modules, humanised settings). Biased training = false positives on unusual
  legit players: high-polling mouse, low FPS, trackpad, accessibility setups, Bedrock touch.
- **Drift:** cheat updates, new legit techniques (mace), client changes invalidate models.
  Retrain and shadow-evaluate continuously.
- **Output is a probability, not proof.** Use it as a VL contributor, a staff-review prioritiser,
  or a mitigation trigger (reduced reach/damage while uncertain — the Polar model). Never sole
  autoban.
- **Deterministic first.** If physics/order/geometry already proves it, ML adds only opacity.

### 2.8 Cloud / hybrid

Polar (subscription, simulation + ML in cloud), Intave (free base + paid cloud ML), Matrix
(cloud ML) ship features or packet-derived data to vendor servers. Wins: model stays hidden from
decompilation, inference math stays off your tick thread, vendor aggregates cheat data across
servers. Costs: constant-connection dependency, player data leaving your server, recurring cost,
and you cannot audit why someone was flagged. For a small practice server this is usually
overkill; for a network at scale it's how several big names operate.

### 2.9 Client-side mods / verified clients

Lunar Client and Badlion Client run anticheat *inside* the client and attest to servers that the
client is unmodified (historically Badlion's GCheat/BAC, Lunar's server-side integration). If the
attestation holds, whole cheat clients are excluded by construction — the strongest guarantee
available. The price: you exclude vanilla/Fabric/Forge players, which for a crystal practice
server (where Fabric + performance mods are standard) is usually unacceptable, and attestation
has historically been spoofed. Most practice servers instead publish an allowed-mod list and run
server-side detection. Note the grey area no anticheat can settle: small totem pop, crystal
optimiser mods — that's policy, not detection.

### 2.10 Mitigation vs detection/punishment

Two response families; mature anticheats use both, for different check classes:

| Response | Use for | Risk |
|---|---|---|
| Cancel / setback / mitigate immediately | Deterministic impossibilities: simulation offset, phase, reach raytrace miss, through-wall hit, bad packets, impossible scaffold geometry | Rubber-banding legit players if your state desynced; naive setbacks can themselves be exploited to negate fall/velocity |
| Flag → VL/buffer → alert → punish at threshold | Statistical/heuristic: aim, autoclicker, killaura patterns, auto-totem, scaffold cadence | Cheater ruins a match before the ban; thresholds are population-dependent |

**Buffers and decay** are how flags become decisions: each flag adds weight (scaled by severity),
clean time decays the buffer toward zero, alert/punish only on crossing. One lag spike never bans;
sustained cheating accumulates. Per-check VL, not one pooled score — repeated trips of the same
check mean more than one trip each of many. Decay must be time-based, not packet-count-based, or
timer/blink manipulates it. VL shouldn't reset on relog (cheaters relog to clear it) nor persist
forever (one bad-lag day bans you next week).

**Ban waves** (Watchdog model) delay punishment to deny cheat developers instant feedback on what
got detected. For practice: instant *mitigation* (cancel/setback/kick from ranked) plus
delayed/confirmed bans for statistical checks, with replay evidence attached.

### 2.11 Replay / evidence systems

Record packet streams (or reconstructed state) per player in a ring buffer; on flag, export the
window around it. Staff review the actual hits instead of trusting a VL number; appeals get an
answer; confirmed bans and verified-legit scrims become labelled training data if you ever do ML.
Evidence numbers in every alert — reach 3.42, offset 0.18, click CV 0.03, ping 182, TPS 19.8 —
are the cheap version of the same idea: staff must be able to judge without trusting the score.
ac130 logs evidence lines for every buffer-crossing flag.


---

## 3. Physics reference numbers

The constants every movement/combat check is built on (Java edition):

| Quantity | Value |
|---|---|
| Tick | 50 ms (20 TPS); one movement packet per tick legit |
| Gravity | 0.08 /tick, then vertical drag ×0.98: `vy = (vy − 0.08) × 0.98` |
| Airborne horizontal drag | ×0.91 /tick |
| Ground drag | slipperiness × 0.91 → 0.546 on stone (0.6 × 0.91), ~0.89 on ice (0.98 × 0.91) |
| Ground accel | walk 0.1, sprint 0.13 |
| Air accel | 0.02, sprint 0.026 (this is what strafe checks model) |
| Jump impulse | 0.42 (+0.1 × (JumpBoost+1); sprint-jump adds 0.2 forward push) |
| Input scaling | 0.98; sneak ×0.3 (+Swift Sneak); sprint = ×1.3 movement-speed attribute |
| Effects | Speed +20%/level, Slowness −15%/level |
| Terminal speeds | walk 4.317 b/s, sprint 5.612, sprint-jump 7.127, sneak 1.295 |
| Step height | 0.6 blocks (auto-step) |
| Entity reach (survival) | ~3.0 blocks eye→hitbox (block reach ~4.5) |
| Velocity packet clamp | ±3.9 /axis |
| Knockback | horizontal velocity halved, then KB subtracted (`v/2 − kb`); vertical `min(0.4, vy/2 + strength)` if on ground; scaled by (1 − KB resistance), full netherite = 40% |
| Sprint-KB | needs ≥84.8% attack charge; attacker sprint cancels, horizontal speed ×0.6; can't combine with crit/sweep |
| Swimming | accel 0.02, drag keep 0.8 (0.9 sprint-swim, 0.96 Dolphin's Grace) |
| Soul sand / honey | motion ×0.4 standing in them |
| Elytra glide | ~10 blocks forward per block lost at best glide; min sink ~1.5 m/s at 12–15° up-pitch; stall >~30° up; hitbox 0.6 cube; firework boost 33.5 b/s in look direction for ~1.5/2/2.5 s |
| Crystal explosion | power 6 (charged creeper); anchor outside Nether power 5 + fire |
| Mace smash | falling >1.5 blocks, not gliding; +4 dmg/block first 3, +2/block 4–8, +1/block 9+; negates fall damage; shockwave radius 3.5 |
| Mouse rotation quantum | `(sens × 0.6 + 0.2)³ × 1.2` degrees per mouse count |

Sources: [legacy motion physics](https://skills.lc/owengregson/Mental/owengregson-mental-claude-skills-legacy-motion-physics-skill-md),
[speed calculator](https://mossbackstudio.com/tools/minecraft-walking-speed-calculator/),
[minecraft.wiki Glide](https://minecraft.wiki/w/Glide),
[minecraft.wiki Sprint-knockback](https://minecraft.wiki/w/Sprint-knockback),
[mace/wind mechanics](https://shardsense.com/knowledge/mace-and-wind-charge-mechanics).

One legit technique every velocity check must respect: **jump-reset** — sprint-jumping timed
right after the velocity packet legitimately cancels much of the horizontal knockback. Velocity
checks must simulate inputs, not just compare displacement, or they flag good players.

---

## 4. Cheat categories and the checks for each

### 4.1 Movement

Under simulation, most of these are one check ("offset from legal set") with named attribution.
Under threshold designs they're separate checks with separate exemption lists — which is why they
leak.

| Cheat | What it does | Detection |
|---|---|---|
| Speed / BHop / Strafe | Move faster than physics allows; air-accelerate sideways beyond 0.02/0.026 model; omni-sprint (sprint sideways/backwards) | Simulated horizontal offset. Simulation catches ~0.01–1% tweaks; thresholds miss 1–2% inside margin |
| Fly / Glide / Hover / Jetpack | Ignore gravity, hover, rise without cause | Vertical simulation: gravity must apply. Exempt-states: levitation, slow-falling, riptide, elytra, vehicles, pistons, slime/honey, cobweb, bubble column, powder snow, scaffolding, ladders |
| Spider / Climb / Step | Climb walls; step up full blocks | Climbable max ~0.15/tick; step height 0.6 — a 1-block instant rise with no jump arc is impossible |
| Jesus (liquid walk) | Walk on water/lava surface | Support where no support exists; swimming physics vs surface walking |
| NoFall / GroundSpoof | Lie about `onGround` to negate fall damage (or claim airborne on ground for anti-hunger) | Reported onGround vs simulated collision/support probe; fall distance accounting. Response can be *apply the fall damage*, not just flag |
| Timer | Client ticks faster than real time (1.05×–2×) — underpins fast-eat/bow/place | Movement-packet balance vs wall time over a window; Grim claims 1.005×. Must tolerate lag bursts (packets held by network, then flushed) — balance with capped debt |
| Velocity / AntiKB | Take reduced or zero knockback | After transaction-acked velocity packet, simulate KB + inputs + drag + collision; compare taken %. Account KB resistance, jump-reset, W-tap, shielding, Blast Protection (15% explosion KB resistance/level), wind/mace shockwave |
| ElytraFly / control | Powered flight without rockets; altitude gain; instant direction change | Glide physics is pitch-steered: speed/acceleration vs pitch, altitude gain needs rocket/riptide/wind. Grace after fireworks/riptide/wind/KB, hard cap still enforced |
| Scaffold / Bridge / Tower / SafeWalk | Auto-place blocks under/behind you, sprint-bridge, pillar at inhuman rate, auto-sneak at edges | Placement geometry: raytrace eye→clicked face must hit; face the player can't see, block inside own body, impossible cardinal distance; rotation snap >~60° yaw/45° pitch within 2 ticks then back; repeated exact pitch; tower >~3 blocks/s vs normal pillar ~2/s; perfectly timed cadence. Legit god/ninja bridging looks similar — buffer several signals, exempt Bedrock/touch |
| Sneak / Sprint / NoSlow | Sneak at full speed; sprint while eating/blocking/drawing bow; keep-sprint after hit | Sneak ×0.3 model; item-use slowdown state in simulation; sprint conditions (food, blindness, use state) |
| Phase / NoClip | Walk through blocks | Collision penetration in simulation |
| Blink | Freeze packets, move, flush burst — teleport-like | Silence >~0.6 s then ≥8-packet burst + >4-block jump. A real connection freeze looks identical — buffer heavily |
| Freecam (movement side) | Camera leaves body | Server sees idle/unchanged packets — largely undetectable until it *interacts* from the freecam position, then reach/raytrace/occlusion catches the interaction |

### 4.2 Combat

| Cheat | What it does | Detection |
|---|---|---|
| Reach / Hitbox | Hit from 3.1–6 blocks; expanded hitboxes | Rewound raytrace eye→look→hitbox entry (§2.5). Vanilla ~3.0; good ACs resolve 3.01, threshold ACs flag 3.8+ and ghost reach lives in the gap |
| Hit through walls / GhostHand | Hit through blocks | Same raytrace + block occlusion against latency-compensated world. Strong signal; still buffer for block-change desync |
| KillAura | Auto-attack everything in range, any direction | Angle: target outside look vector (products use ~65–85° FOV); multi-target same tick; target switch <~60 ms; attacks without swing/rotation; silent aim (snap to target 1 tick, snap back); packet order (attack after Flying = Post); hitting entity IDs never sent to the player; sweeping many distinct entities vs human 2–3. In a duel, camera mismatch is the signal — tolerance = target angular size + margin, require a run, never one hit |
| AimAssist / AimBot | Smoothly pulls crosshair to target | GCD/off-grid (below), angular velocity/accel distributions, overshoot-correction, tracking occluded targets, snap-before-hit, perfect-aim ratio |
| AutoClicker | Synthetic CPS, left or right | Interval distribution, not CPS alone: CV, kurtosis/skewness, repeated patterns, tick-aligned bursts, hit/miss behaviour. Human intervals heavy-tailed; uniform-random = bounded band (excess kurtosis <0.5 over 200 intervals); metronome CV ≤0.05/48 intervals; sustained 18+ CPS for a minute. Product hard caps ~18–22 CPS. **Crystal legit burst CPS breaks naive caps** — split left/right, split context (placing vs attacking), sustained + distribution only |
| TriggerBot | Attacks the instant crosshair enters hitbox | Reaction-time distribution vs crosshair-entry events; metronome consistency |
| Criticals | Every hit a crit via spoofed mini-hop / onGround=false while grounded | Crit requires falling (vy<0, airborne, not sprinting); simulation + fall-distance state catches the spoof |
| FastBow / AutoBlock | Instant full-charge shots; block while attacking | Bow draw ticks vs projectile speed/damage; blocking packet order/timing vs attack |
| Backtrack / FakeLag | Delay incoming entity updates to hit old positions; fake latency for slack | Transaction/keepalive divergence, entity-update delay patterns, rewind-window abuse; cap compensation (§2.4) |

**The GCD check, concretely.** A mouse reports integer counts. Vanilla converts counts to
rotation with a sensitivity quantum: step = `(sens × 0.6 + 0.2)³ × 1.2` degrees per count. So
every legit yaw/pitch delta is an integer multiple of that step. Take the GCD of the last ~40
small pitch deltas (0.01–3°), recover the step, invert it to a sensitivity. Deltas that don't fit
any grid = synthetic rotation. Caveats: cinematic camera smoothing, protocol quantisation,
mid-session sensitivity changes, high-polling mouse + low FPS artefacts. Aim assist that rounds
to the grid and adds jitter defeats pure GCD — then you're back to over-time statistics. Never
ban on GCD alone.

### 4.3 Player / automation

| Cheat | What it does | Detection |
|---|---|---|
| AutoTotem | Refills offhand totem instantly after every pop | Reaction 1–2 ticks after pop, repeated, fixed click sequence, while moving/attacking. Crystal totemming legit is *fast* — require repeated inhuman reaction + sequence regularity, buffer heavily |
| ChestStealer / InvManager / AutoArmor | Loot/organise/equip at script speed | Click rate + regularity, cursor travel distance between slots, clicks always in same client tick, packet order (inventory click before Flying). Note 1.19.4+ GUI action packets |
| InventoryMove | WASD movement with a container open | Vanilla: screen open ⇒ no movement input. Own-inventory vs chest distinction matters |
| FastEat / FastUse | Eat/drink/use faster than item duration | Use-duration ticks (food/potion ~32-tick class). Server already enforces much of this; some ACs ship FastEat off by default for that reason |
| FastPlace / FastBreak / Nuker | Place/break at script rate; break many blocks/tick, through walls | Place/break rate vs click + held-use delay — **held right-click repeats every ~4 ticks, but clicking skips the held delay, so fast click-placing is legit**; a check treating <4-tick placements as impossible false-flagged crystal players and was removed by one AC. Nuker: blocks/tick, break reach/raytrace, tool/effect-adjusted break time |
| CrystalAura / AnchorAura | Auto place+detonate crystals/anchors, auto-surround, auto-city | Crystals broken the moment they spawn; hits on entity IDs never sent; two crystals one tick; tick-order inside the client tick that hand/macro doesn't produce; silent rotation returning *exactly* to prior angle after place/break; anchor place→charge→detonate sequence timing/order; surround/burrow placement geometry. Highest-value custom check family for a crystal server — and highest FP risk. One-tick anchor chains turned out hand-producible and were removed as a rule by one AC; same-tick + silent-rotation rules retained |
| NoRotate / invalid rotation | Pitch outside ±90°, NaN yaw, head/body mismatch | Packet validation; rotation frozen while moving/attacking in ways vanilla forbids |

### 4.4 Packet / crash

| Cheat | Detection |
|---|---|
| BadPackets | Impossible pitch, NaN/Infinity/out-of-world position, invalid slot, illegal packet sequence, attack/use while screen open, sprint/use state contradictions, packet flood. Cancel + flag; kick at VL |
| Crashers | Oversized/invalid NBT, book/sign/entity data, position exploits. Validate lengths, rate-limit, cancel + kick. Paper patches many already |
| PingSpoof / Disabler | Transaction ordering/divergence/stall rules (§2.4); fake latency to buy reach/movement slack |
| Timer / Blink | Cross-listed in movement; both are packet-timing checks at heart |

### 4.5 Visual cheats — the honest section

**ESP, XRay, Freecam, tracers, storage ESP: a server anticheat mostly cannot detect these.**
They render information the server already sent the client; nothing comes back over the wire to
measure. The server-side answers are *mitigation*, not detection:

- **Anti-ESP packet masking:** don't send entities/blocks the player can't legitimately see
  (hide players behind walls, obfuscate ore blocks until exposed). Costs CPU and can cause
  pop-in; standard on big servers.
- **Interaction catches:** freecam that clicks/hits from the camera position produces impossible
  reach/occlusion — detectable as combat checks, not as "freecam".
- **Statistics:** XRay shows up as ore-break rates and tunnel geometry over hours — a staff-review
  signal on survival servers, irrelevant to practice.
- **Client-side attestation** (§2.9) is the only real answer, with its exclusion cost.

Any anticheat claiming ESP/freecam *detection* server-side is selling something. (Matrix lists a
Freecam check; what it can actually see is movement/interaction anomalies around it.)

### 4.6 Ghost clients — why they're the hard mode

A ghost client (closet cheating) is built to stay inside every invariant: reach 3.05–3.15,
velocity 92–98%, autoclicker randomised inside human distributions, aim assist low-FOV and
grid-rounded, modules that only act when the player is already roughly aiming. Against threshold
checks they're invisible by design. Against simulation, physics tweaks still show — 0.01% speed
is 0.01% — but aim/click ghosts break nothing deterministic, so detection becomes statistical:
long windows, population baselines, replay review, and accepting that some closet cheaters are
caught in days, not minutes, or only by staff watching. This is also why **mitigation** matters
for ranked: if you can't prove it yet, you can still cancel the 3.2-block hit.

---

## 5. False-positive traps — especially modern PvP

What legit crystal/anchor/mace play actually looks like, and which naive checks it kills:

- **Crystal:** place on obsidian/bedrock, 2 air blocks above; detonate on any damage; power-6
  explosion; shield blocks since 1.19.3, axe disables shield 5 s. Core loop place obsidian →
  place crystal → hit crystal, alternating clicks, rolling fingers, per-slot keybinds, very fast
  clicking at high level. D-tap/double-pop, hit-crystal, single-tick D-tap, pearl flashing,
  airplace, triple-tap — all legit, all look automated.
- **Anchor:** charge with glowstone (1 charge enough, max 4, no extra damage), power-5 explosion
  + fire outside the Nether, place at feet, three hotbar swaps per cycle, spammable/airplace
  double-click. One-tick chains are hand-producible.
- **Totem:** cancels fatal damage, leaves 1 HP, Regen II 45 s, Fire Res 40 s, Absorption II 5 s —
  that 5-second window decides the next exchange, so instant refill is core skill, not a cheat
  tell by itself.
- **Mace/wind:** smash negates fall damage and shockwaves entities within 3.5 blocks; wind charge
  at feet launches ~6–8 blocks and negates fall damage down to launch height; wind → smash →
  Wind Burst → smash chains are legit vertical movement. Mace swap mid-fall is a fast hotbar swap
  + attack. Fly/Velocity/NoFall checks must model these as velocity packets + fall-distance
  resets, not exemption timers.
- **Sword (1.9+):** attack cooldown, sweep, crits, shield/axe, W-tap/jump-reset. High CPS
  clicking *between* cooldowns is common and mostly harmless; autoclicker relevance is hit
  timing/consistency, not raw swing CPS.

**The hot list** — checks that false-positive on practice servers if built naively:

1. Autoclicker CPS cap / FastPlace (crystal/anchor burst, drag/butterfly clicking) → context-split, sustained + distribution only.
2. InventoryMove / AutoTotem / ChestStealer rate (totem refill, armour swap) → sequence + reaction, repeated.
3. Velocity / Fly / NoFall (power 5–6 explosion KB, wind charge, Wind Burst, pearl, mace fall negation) → simulation with explosion/wind velocity transaction-acked.
4. Reach / Hitbox (explosion-launched victims, high-speed strafing, 100–250 ms ping) → rewound raytrace only.
5. Scaffold / FastPlace geometry (obsidian surround, airplace, anchor at feet while jumping) → crystal-specific geometry allowances.
6. Timer (lag burst after explosion particles / TPS dip) → balance window, TPS-aware.
7. Aim / GCD (180° flicks to place crystal behind you, sensitivity/DPI changes, cinematic camera) → combat-context only, long windows.
8. KillAura angle (hitting the crystal entity, not the opponent; multi-entity explosion chains) → exclude crystal/anchor entities from aura angle, or handle separately.

How practice servers actually tune: Grim as base is common; community Grim+Vulcan dual configs
explicitly *loosen* KillAura/Flight/Speed/Scaffold/Timer/Autoclicker/Criticals/Strafe where legit
bridging/rage-clicking false-banned, *tighten* reach/velocity, instant-setback scaffold/flight/
speed, cap max ping, throttle alerts. The crystal-server rule of thumb: an anticheat that flags
clean high-CPS play or a lag spike is as bad as none — verify by playing legit high-CPS sessions,
and hold 20 TPS under explosion load or everything stutters and every check degrades.

Practical tuning order: alert-only first 2–4 weeks; per-kit thresholds (crystal vs sword vs
mace); ranked = mitigate + kick, unranked = alert; staff replay review before ban for statistical
checks; publish the allowed-client/mod list.

---

## 6. Lag, ping, TPS, exemptions

False positives are a **synchronisation problem, not a threshold problem**.

- **High ping:** don't suppress checks above a ping cap as the primary strategy (Negativity's
  default: no alerts >150 ms — a cheat haven, and distant legit players left unprotected in
  ranked). Transaction-compensate instead; widen the *rewind*, not the *reach*; cap compensation;
  put ping/TPS/client version in every alert; queue by ping if competitive integrity needs it.
- **Packet loss / jitter / freezes:** balance-based timer, buffer/decay, require runs. Silence +
  burst alone ≠ blink; a real freeze is identical.
- **TPS drops:** a >50 ms server tick delays outbound state and inbound processing. Wall-time
  checks must account via transaction RTT + server tick; soften statistical checks below
  ~19–19.6 TPS (Negativity <19, Karhu <19.6) but keep deterministic simulation — it's tick-based,
  not wall-based. Fix performance first: crystal explosions + entities are the load; the
  anticheat on Netty threads shouldn't add main-thread MSPT.
- **Exemptions → states.** Teleport, vehicle/boat, riptide, levitation, slow-falling, piston
  push, slime/honey, cobweb/berry/soul-sand/powder-snow, bubble column, climbables, swimming,
  elytra+rocket, wind charge/Wind Burst, explosion KB, pearl teleport, respawn/join/world-change,
  gamemode/ability change, attribute/effect change. Each must enter the model via
  transaction-acked state change with exact start/end — not "exempt 20 ticks". Where your model
  doesn't cover a state yet, exempt narrowly, log it, and watch exemption-usage rate as telemetry:
  cheats farm exemptions.
- **Why simulation beats thresholds, once more:** a threshold is one number for all contexts
  (ice vs stone vs cobweb vs KB vs 250 ms) — loose enough for legit means ghost cheats fit under
  it; tight enough to catch ghosts means legit falses. Simulation's legal set is context-exact,
  so offset is evidence with magnitude.


---

## 7. The named landscape

| Anticheat | Type | Status / license | Strengths | Weaknesses |
|---|---|---|---|---|
| **GrimAC** | Packet + simulation + transactions + rewound reach | Open, GPL-3.0; 1.8–26.3, Paper/Folia/Fabric; 2.0 feature-complete, premium heuristics planned; Geyser exempt | The open state of the art: 1:1 movement replication, per-player world replica, latency/inventory compensation, async Netty, 3.01 reach / 1.005 timer claims | Movement-centric — aim/autoclicker heuristics historically absent/premium; GPL copyleft if you distribute a derivative; feature-complete = bugfix mode |
| **Vulcan** | Packet-level heuristic, 100+ checks | Closed, ~$19.99 once, PacketEvents | Combat-heuristic breadth Grim lacks (Aim/KillAura/AutoClicker/Reach/Velocity/Criticals/FastBow + movement + scaffold/badpackets); commonly paired Grim+Vulcan | Closed; heuristic FP tuning burden — config packs sold separately suggests defaults aren't practice-ready |
| **Matrix** | Prediction rewrite + cloud ML | Closed, paid/subscription, PacketEvents + token | Broad check list incl. Freecam/Baritone/FastEat/FastBow claims; their anticheat-history writeup is genuinely good | Closed, token/cloud dependency |
| **Spartan** | Packet heuristic (ProtocolLib) | Paid ~$24.99; one comparison lists source as GPL-3.0 — conflicting claims, verify before relying | Broad checks, long-lived, Bedrock checked | Heuristic-era design, ProtocolLib dependency |
| **Negativity** | Threshold/heuristic, multi-platform | v1 free, discontinued (≤1.17 era); v2 paid, source-available (Sponge/Minestom/Fabric) | Platform abstraction, simple config, ping/TPS alert-suppression defaults | Poor movement/combat by community assessment; lacks elytra/NoSlow-class checks. Borrow the lag-suppression UX, not check quality |
| **Themis** | Lightweight movement + reach | Free, all-rights-reserved (not open source), 1.17–1.21.10, Spigot/Paper, checks Bedrock via Floodgate | Efficient movement set (Fly/Speed/NoFall/Jesus/Step/Timer/Elytra/Boat/Climb/Blink), per-check actions, actually checks Bedrock | Movement-only focus, weak combat. Borrow Bedrock handling if you ever support Geyser |
| **Hawk** (original) | Packet framework, observe-only statistics | GPLv3, 1.7.10/1.8.8 only, discontinued, never 1.9+ | 29 modules, no dependencies (raw Netty/NMS), framework design | Dead for modern versions. (Unrelated modern commercial "HawkAC" exists — don't confuse them) |
| **Kauri** | Closet-cheater-focused heuristic | Was premium, free since v2.18.1, inactive; 1.7.10–1.18 era | Lightweight, closet focus in its era | Dead, pre-1.20 physics. Historical only |
| **Karhu / Open-Karhu** | PacketEvents + transaction sync, modular | Educational open-source release of a former commercial AC | Readable architecture for learning: transaction handler → checks → fail/alert/DB, TPS lag detection | Not maintained as a production 1.21 AC. Borrow structure ideas; verify license before reuse |
| **NoCheatPlus** | Threshold/exemption (the ancestor) | Open GPL-3.0, listings to 1.21 | Vanilla-mechanics enforcement, config/VL action system concepts | Threshold model = bypass-spec problem |
| **Intave** | Simulation + heuristics + cloud ML | Free base, source-available (PolyForm Perimeter) + paid cloud | Scale claims (thousands of players), simulation + ML | Cloud dependency, data sharing, cost |
| **Polar** | Simulation + ML, cloud | Subscription, needs constant cloud connection | Mitigation-while-uncertain model (reduce advantage instead of instant ban) | Cloud dependency, cost, unauditable flags |

**Why Grim is the reference:** it enumerates legal behaviour instead of cheats, so physics-breaking
modules are caught without new patterns; transactions + replication remove lag as both excuse and
false-positive source; async design scales; version-correct collision detail removes whole FP
classes. Its blind spot is precisely what breaks no physics — aim assist, autoclicker, triggerbot,
crystal aura with legal geometry/timing. That blind spot is the niche ac130 is built for, and the
recommended production setup from the research is Grim for movement/reach/velocity/timer with a
custom layer like ac130 on top — not a from-scratch Grim clone.

**Licensing caution:** GPL-3.0 (Grim/Hawk/NCP) means distributing a derivative requires source
under GPL. Running unmodified Grim alongside your own separate plugin via its API is different
from copying its code. Physics constants and packet-order facts are not code; reimplement from
vanilla behaviour and document clean-room sources. ac130 contains no Grim code.

---

## 8. Performance and threading (the part that kills servers)

- Netty threads (default ~4) handle packets; per-player order is preserved on its channel.
  Checks there keep the 50 ms main-thread tick free — but you **cannot** touch Bukkit
  world/entities safely from Netty. Hence per-player replicated state, immutable snapshots, and
  queueing punishments/teleports back to the main/region thread (Folia: entity scheduler).
- Cost drivers: simulation branching (input combinations × collision boxes), world-replication
  memory (Grim 16–64 KB/chunk/player — 200 players × view distance is the real budget), reach
  rewind history (~1–2 s ring buffer of per-tick positions), raytraces per attack (cheap), ML
  inference (keep off the tick thread / off-server).
- Backpressure: if the check queue falls behind, degrade to alert-only and skip statistical
  checks. Never block the packet pipeline — blocking is lag for everyone plus timeouts. Measure
  MSPT and per-check timings; every check needs a kill-switch.

---

## 9. ac130 (ItsuGuard) — what it uses, what it refuses to do, and the road to simulation

*State as of 2026-12-18, build in progress: foundation + all 11 check families implemented,
unit tests passing (6/6), shaded jar built, local Paper boot/bot test next. Nothing here is
deployed on Kaity's PC or VPS; it runs on the local VM only.*

### 9.1 Design choices

- **Packet-level, PacketEvents, shaded + relocated.** Detection inputs come from the packet
  stream on Netty threads; Bukkit is touched only via queued main-thread work. Paper events are
  for semantic state and punishment execution only.
- **Alert-first.** Every check is configurable (`enabled, buffer, decay-per-sec, alert-vl,
  punish-vl, action`), statistical checks default to alert-only with punish effectively disabled,
  and the config header says to calibrate on your own population before any kick. Only
  BadPackets kicks by default (at VL 8) — deterministic impossibilities, not statistics.
- **Buffer + decay VL per check.** Flags add weight, clean time decays, alerts fire on
  buffer-crossing with evidence numbers (check, VL, ping, TPS, detail string) and an evidence
  log line. Alert cooldown per player/check (5 s default) so staff chat isn't flooded.
- **Transaction pings.** Vanilla Ping packets measure true RTT and acknowledgement order
  (configurable interval, 20 ticks default; can be disabled if another anticheat owns
  transactions). Reach compensation is capped at 500 ms perceived ping — beyond that, tolerance
  stops growing.
- **Lag honesty.** Statistical checks suppress below 18.5 TPS; join grace 3 s, teleport grace
  1.5 s; deterministic checks keep running. Ping and TPS ride along in every alert.
- **Crystal-aware by construction.** Left/right click streams evaluated separately; clicker
  checks are distribution-based (CV/kurtosis over ≥50 samples at ≥8 CPS), not CPS caps; crystal
  checks look at tick-order and silent-rotation return, not place rate; aura angle excludes the
  crystal-hitting case by design intent; movement sanity uses a conservative 1.35× state-speed
  margin with special-ground handling (ice/slime/honey/soul-sand/cobweb/powder-snow/berry/
  ladder/vine/scaffolding/water/lava/swimming) rather than tight caps that would false on
  explosion launches.

### 9.2 Check families implemented

| Check | Method | Default action |
|---|---|---|
| `badpackets` | Invalid pitch/position (NaN, out-of-world), attack while inventory open, attack on unknown entity ID, invalid slot, sub-human swing interval | Kick at VL 8 |
| `timer` | Movement-packet balance vs wall time, 120 ms headroom for lag bursts, weight scales with excess | Alert |
| `reach` | Eye→hitbox distance vs 3.0 + 0.15 tolerance + ping-scaled extra (capped), position-history rewind | Alert |
| `occlusion` | Raytrace eye→target against blocks; hit through a block flags | Alert |
| `killaura` | Attack angle >78° off crosshair; snap-before-hit; target switch faster than human | Alert |
| `autoclicker` | Left/right separately: CV <0.12 (metronome) or kurtosis <−0.6 (bounded uniform band), ≥50 samples, ≥8 CPS | Alert only, punish disabled |
| `aim` | GCD/off-grid rotation analysis with sensitivity recovery | Alert only, punish disabled |
| `scaffold` | Place reach, place angle >82°, sprint-bridge exact-pitch streaks | Alert |
| `crystal` | Place+break <24 ms streaks, silent-rotation exact return, anchor charge <30 ms after place | Alert only, punish disabled |
| `inventory` | Move-while-inventory-open, window/container click rates, auto-totem refill reaction streaks | Alert only, punish disabled |
| `velocity` | Took <30% of expected knockback (with cobweb/slime exemptions) | Alert |
| `movement` | **Sanity only, deliberately weak:** state speed cap ×1.35 margin, impossible step, hover (10+ ticks), airborne rise, ground spoof. Setback exists but defaults off | Alert |

Pure-logic core (geometry/AABB raytrace, angles, timer balance, violation tracker, click
statistics, GCD math) is unit-tested independently of the server: 6/6 tests passing at time of
writing, covering geometry, legit/fast/burst timer behaviour, VL buffer/decay, clicker stats
and GCD recovery.

### 9.3 What ac130 deliberately does not do

- **No movement simulation.** The `movement` check is a sanity net for blatant fly/speed, not a
  Grim competitor, and it doesn't pretend otherwise. Tight movement enforcement is Grim's job;
  run Grim alongside for movement/reach/velocity/timer if this ever goes near production.
- **No autoban on statistics.** Autoclicker, aim, crystal and inventory checks cannot punish by
  default config. They're staff evidence.
- **No ESP/freecam/XRay claims.** Server-side, those aren't detectable (§4.5); ac130 doesn't
  sell the lie. Anti-ESP masking is a possible future mitigation, not a check.
- **No ML.** No labelled dataset exists yet; hand-tuned statistics first, ML only after replay
  data from staff-confirmed cases (§2.7).
- **No client attestation, no cloud.** Vanilla/Fabric players stay welcome; no player data
  leaves the server.
- **No ViaVersion/Bedrock physics matrix.** Target is modern Paper 1.21.x. Cross-version physics
  is most of Grim's complexity budget; ac130 declines to spend it.
- **No code from Grim or any GPL anticheat.** Ideas and physics facts only, reimplemented.

### 9.4 Roadmap toward simulation (if Kaity ever wants to own movement)

Ordered by value, following the research MVP:

1. **Harden what's here:** local Paper boot + bot tests, legit high-CPS crystal sessions against
   every check, ping/jitter/loss matrix (0/50/150/250 ms), TPS-drop behaviour, alert precision
   measured as flags per 100 player-hours per check/kit/ping bucket. Every false positive becomes
   a regression test; every bypass becomes a cheat test.
2. **Replay/evidence export:** packet ring buffer per player, export on flag, click-to-review for
   staff. This is also the dataset pipeline for any future ML.
3. **Per-kit thresholds:** crystal vs sword vs mace configs; ranked mitigate+kick, unranked
   alert-only.
4. **Narrow simulation, shadow mode:** 1.21.x-only movement prediction for ground/air/water/
   climb/cobweb/knockback/explosion/wind/basic-elytra, running alert-only *alongside* Grim flags
   for months, compared flag-for-flag, before it ever enforces anything. Do not start here;
   starting here is how anticheat projects die.
5. **ML last:** offline training on replay-labelled data, shadow scoring, staff-review queue.
   Probability as VL contributor, never sole autoban.

---

## 10. Testing and tuning, briefly

- **Matrix:** legit clients (vanilla/Lunar/Badlion/Fabric as allowed) × kits (crystal/anchor/
  mace/sword/elytra) × ping (0/50/150/250 ms + jitter/loss) × TPS (20, induced 15) × skill
  (novice, high-CPS legit, god-bridge, D-tap, wind-mace chain, jump-reset) vs cheat modules at
  blatant *and* ghost settings (reach 3.1/3.5, velocity 90/50%, timer 1.05/1.2, low aim assist,
  randomised autoclicker, crystal aura, auto-totem) — private test server only.
- **Unit:** physics/geometry/statistics against recorded traces and synthetic jitter (ac130's
  core tests are this layer).
- **Shadow deployment:** alert-only live, measure precision before enforcing. FP budget example:
  deterministic <1 FP per 10k matches; statistical alert precision >50% staff-confirmed.
- **Regression:** version bumps rerun the matrix — physics/packet changes are silent FP sources.
- **Load:** bot players + explosion spam; measure Netty CPU, MSPT delta, memory per player,
  alert-flood behaviour.
- **Policy:** publish rules and allowed mods, check *categories* (not thresholds), and an appeal
  process. Threshold obscurity is fine; policy obscurity destroys trust.

---

## Sources

- GrimAC (primary, opened 2026-12-18): https://github.com/GrimAnticheat/Grim
- History, transactions, simulation, ML: https://matrix.rip/blog/history-of-minecraft-anticheats
- Reach rewind/raytrace: https://www.sheriffguard.com/blog/reach-and-hitbox-checks
- Physics: https://skills.lc/owengregson/Mental/owengregson-mental-claude-skills-legacy-motion-physics-skill-md ·
  https://mossbackstudio.com/tools/minecraft-walking-speed-calculator/ ·
  https://minecraft.wiki/w/Glide · https://minecraft.wiki/w/Sprint-knockback ·
  https://dulkir.com/slop/mc-259487-jump-reset.html
- Crystal/anchor/totem: https://crystalpvpclient.com/ · https://moonrisesmp.net/guides/how-to-crystal-pvp/ ·
  https://bestminecraftservers.gg/blog/best-crystal-pvp-servers · https://ac.swiftsmp.com/wiki
- Mace/wind: https://shardsense.com/knowledge/mace-and-wind-charge-mechanics · https://chunkscan.com/mace
- PacketEvents/ProtocolLib/landscape comparison: https://protocollib.net/ ·
  https://guide.astroworldmc.com/packetevents-vs-protocollib · https://counterac.com/compare
- GCD/aim/autoclicker/ML: https://imjesse.online/ ·
  https://akiraghost.com/blog/how-minecraft-anticheats-detect-autoclickers/ ·
  https://github.com/aethelreborn/AethelAC · https://modrinth.com/project/X1sfWl9U ·
  https://modrinth.com/plugin/intave
- Landscape: https://modrinth.com/mod/themis-anti-cheat ·
  https://sueta.me/projects/sueta/hawk-anticheat-mc-1-7-10-1-8-8 ·
  https://raw.githubusercontent.com/frizelr4927/Negativity/master/README.md ·
  https://l10n-v3.smd.pages.dev/e/anti-x/ac/ · https://deepwiki.com/nuym/Open-Karhu ·
  https://minecraft.pl/en/wiki/plugins/catalog/vulcan · https://minecraft.pl/en/wiki/servers/anti-cheat
- Checks/scaffold/inventory: https://www.technotech.shop/docs/mcanticheat/checks-movement/ ·
  https://www.terminusclient.com/en/learn/what-is-scaffold ·
  https://fairplay.arkflame.com/articles/scaffold-placement-geometry-checks-explained ·
  https://builtbybit.com/resources/hawkac-java-bedrock-anti-cheat.125055/ ·
  https://www.itnetic.com/learn/minecraft-killaura-and-reach-hacks
- Config/tuning examples: https://help.sparkedhost.com/en/article/grim-anticheat-how-to-install-and-configure-it-on-your-minecraft-server-1yw6g5c/ ·
  https://builtbybit.com/resources/ultimate-grim-anti-cheat-config.55006/ ·
  https://builtbybit.com/resources/premium-vulcan-grim-anti-cheat-config.108321/ ·
  https://www.stsstudio.org/breezemc/pvp

*Unverified: closed-source internals and exact thresholds (Vulcan/Matrix/Spartan/Polar/Intave),
exact legit CPS distribution for top crystal players (no primary dataset found — calibrate on
your own population), Grim premium heuristics scope/timing, Spartan license status, and all
performance player-count claims.*
