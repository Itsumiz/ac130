![ac130](assets/ac130-logo.svg)

```text
            __ ____   ___
           /_ |___ \ / _ \
   __ _  ___| | __) | | | |
  / _` |/ __| ||__ <| | | |
 | (_| | (__| |___) | |_| |
  \__,_|\___|_|____/ \___/
```
alert-first packet anticheat — crystal / anchor / mace / sword · Paper 1.21.x, Java 21

**ac130** is an alert-first anticheat for modern (1.20+/1.21.x) Paper PvP
practice servers. Packet-level detection via PacketEvents (shaded and
relocated — no separate PacketEvents plugin needed), staff GUI via Sparrow
UI (same library Riptide uses, also shaded/relocated).

## Install
1. Drop `ac130-0.3.0.jar` into `plugins/` on Paper 1.21.x. Restart.
2. `/ac130 checks` (aliases `/ac`, `/itsuguard`) lists checks.
3. Give staff `ac130.alerts`; admins `ac130.admin`; trusted testers
   `ac130.bypass` (default false — op does **not** bypass).
4. **Run alert-only first.** Calibrate on your population for a few weeks
   before enabling any `action: kick`. Statistical checks should stay
   alert-only permanently; they are staff evidence, not proof.
   `deploy/config-alert-only.yml` is a ready-made fully alert-only config
   (even badpackets does not kick) for calibration deployments.

## Commands
- `/ac130 gui` — Sparrow UI staff menu: players by VL/trust, per-player
  check detail, runtime check toggles, recent alerts.
- `/ac130 alerts` — toggle your alert feed.
- `/ac130 vl <player>` — VL, buffer, click statistics, ping.
- `/ac130 checks` / `/ac130 reload` / `/ac130 debug`.

## Checks
Deterministic first, statistical alert-only, movement last (see
`docs/ideas.md` for where each idea came from):

| Check | Idea | Default |
|---|---|---|
| badpackets | impossible rotation/slot/sequence, attack-in-inventory | alert, kick at VL 8 |
| timer | flying-packet balance vs wall time, lag-burst tolerant | alert |
| reach | eye→hitbox with position-history rewind, ping-capped tolerance | alert + mitigation |
| occlusion | rewound raytrace vs blocks (hit through walls) | alert + mitigation |
| killaura | attack angle, snap-before-hit, target switching | alert |
| autoclicker | interval CV/kurtosis, never a CPS cap (crystal legit is fast) | alert only |
| aim | rotation GCD / sensitivity recovery, off-grid fraction | alert only |
| scaffold | place geometry/angle/reach, sprint-bridge exact pitch | alert |
| crystal | place+break tick-order streaks, silent-rotation return, anchor cycle | alert only |
| inventory | move-while-open, click rate, chest-stealer distinct slots/shift-clicks (real containers only, custom GUI menus excluded) | alert only |
| velocity | expected vs taken knockback, heavy exemptions | alert |
| movement | conservative speed/step/hover/ground-spoof sanity, no-fall, elytra/vehicle gross speed | alert |
| totem | dedicated auto-totem: reaction distribution/consistency, refill method (swap vs clicks vs neither), fighting/moving through an inventory refill | alert only |
| blink | flying-packet gap then tight burst while moving, repeated cycles only | alert only |
| noswing | attack with no swing animation packet around it | alert |
| criticals | repeated mini-hop (tiny upward step) immediately before attacking | alert |
| sprint | sprinting while sneaking / using an item at speed / backwards, sustained | alert |
| block | fast-place rate, fast-break/nuker rate + distinct blocks, dig reach, dig while inventory open | alert |
| simulation | Phase 2 physics-envelope prediction: vertical gravity/drag trajectory, jump velocity cap, horizontal speed envelope + input-acceleration radius (instant air turns/reverses impossible), ground claimed with no support under the AABB. Impulse/special-block exempt, well-timed packets only | alert only |

Every check: buffer + time decay before VL, per-check config
(`enabled/buffer/decay-per-sec/alert-vl/punish-vl/action`), evidence log
lines with check, detail, ping and TPS. Transaction pings measure true
RTT and acknowledgement order (disable in config if another anticheat
owns pings). Mitigation while uncertain: at combat VL ≥ `mitigate-vl`,
implausible attacks are cancelled instead of waiting for a punish.

Exemptions: join/respawn/teleport grace, vehicles, elytra, riptide,
levitation, slow falling, explosions, wind charges, mace/Wind Burst,
creative/spectator, `ac130.bypass`.

## What this does not catch (honest list)
- **Ghost/closet clients** that stay inside physics: low aim assist,
  humanised autoclickers, 3.05 reach. Statistical checks raise suspicion;
  they do not prove.
- **Simulation-grade movement.** Phase 2 adds a physics-envelope
  simulation check (predicted reachable deltas from vanilla constants),
  but it is not Grim-style full re-simulation with input brute-forcing and
  block collision. It is alert-only and needs real-player calibration.
  For movement at Grim level, run Grim alongside (disable ac130
  transaction pings then) and let ac130 be the combat-automation +
  crystal/anchor + staff layer.
- ESP, freecam, xray (visual only — server cannot see them).
- ML aim/click models: not included; needs labelled data from your server.
- Bedrock/Geyser players are not specially handled; exempt them via
  `ac130.bypass` if you support them.

## Build
Normal environment: `./gradlew build` (Shadow relocates PacketEvents +
Sparrow UI). This VM: `./build.sh` (curl Maven resolver + javac + ASM
relocator; Gradle's daemon and Java-through-proxy both fail in the sandbox).
Unit tests cover geometry, timer balance, VL decay, click statistics and
GCD recovery. Local Paper boot + mineflayer bot test results are recorded
in `PROGRESS.md`.

## Layout (Riptide conventions)
Single module, packages by concern: `core` (pure logic, unit-tested),
`check`, `packet`, `state`, `menu`. Config is an immutable snapshot swapped
on reload. Messages use a plain `[ac130]` prefix, dark-gray GUI titles,
aqua accent — same design language as Riptide's `[TH-R]` menus.
