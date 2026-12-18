# Where the ideas came from

Ideas and architecture only — **no code copied** from any of these.
Grim is GPL-3.0; Intave is closed-source. ac130 is a clean-room
reimplementation from vanilla behaviour and published design writing.

## From Grim (design ideas)
- Packet-level detection in wire order, not Bukkit events.
- Transaction/ping synchronisation: know when the client acknowledged a
  state change instead of blind grace windows. (ac130 sends vanilla Ping
  packets; Grim's full transaction queue is more complete.)
- Rewound reach: position history + raytrace eye→hitbox, tolerance capped
  so high ping cannot buy reach.
- Buffer/decay VL instead of single-event punishment; per-check VL.
- The honest conclusion Grim's existence forces: movement simulation is a
  multi-year project. ac130 does threshold sanity and says so, rather than
  pretending. Run Grim alongside for simulation-grade movement.

## From Intave (design ideas)
- Mitigation while uncertain: cancel implausible hits once combat VL is
  high, instead of binary allow/ban. (`thresholds.mitigate-*`)
- Trust/heuristics layering: a 0–100 trust score for staff triage in the
  GUI and `/ac130 vl`, separate from per-check VL. Not a verdict.
- Heuristic checks as slow accumulators: autoclicker/aim/crystal/inventory
  need sustained patterns over time, never one event.
- Simulation-ish movement heuristics with state exemptions (ice, cobweb,
  explosions, wind) rather than one global speed cap.

## From the research report (2026-12-18)
MVP order, crystal/anchor false-positive list (no CPS caps, no place-rate
caps, totem refill is a skill), physics constants (sprint 5.612 b/s,
sprint-jump 7.127 b/s, reach 3.0, GCD quantum `(sens*0.6+0.2)^3*1.2`),
alert-first rollout, evidence numbers in every alert.

## Phase 1 coverage (0.2.0, 2026-12-18)
Kaity approved reading parts of Grim to avoid known mistakes; ac130 stays
clean-room — Grim is GPL-3.0, so ideas/edge-case awareness only, no copied
code, thresholds from vanilla behaviour. New checks: dedicated totem
(reaction distribution + refill method + fighting through refill), blink/
fakelag cycles, no-swing packet order, criticals mini-hop, sprint-state,
fast-place/fast-break/nuker, chest-stealer (real containers only so Riptide
GUI menus cannot false-flag), no-fall, elytra/vehicle gross sanity.

## Phase 2 simulation movement (0.3.0, 2026-12-18)
Clean-room physics-envelope predictor (`core/MovementSim`): vanilla
constants only (gravity, drag, jump velocity, ground/air friction, sprint
caps, sprint-jump boost). Predicts the envelope of reachable next deltas
rather than one position, since input keys are unknown. Deceleration is
always legal (walls/head-bumps), impulses and special blocks exempt,
well-timed packets only (arrival jitter is not physics), ground-support
sampling under the AABB. Alert-only, buffer 5. First bot calibration
caught two false flags (packet-only sprint state, overweight speed flags);
fixed by snapshot sprint state, dt window 35-75ms, weight cap 1 — second
legit bot run (sprint/jump/strafe/sneak/long fall/respawn) zero flags.
