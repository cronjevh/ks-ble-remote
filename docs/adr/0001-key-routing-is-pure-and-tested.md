# 0001 — Key routing is pure, and tested

Date: 2026-12-13
Status: accepted

## Context

Every routing decision in 0.3.1–0.3.19 lived inside one 1 875-line `BleTvRemotePlugin`, interleaved
with webhook posts, `executeCommand` calls, sound playback and the clock. Nothing could be checked
without pressing the remote in a room with a people in the room in it, and three regressions reached that
people in the room before anyone noticed:

- a volume hold took the media fader 82 → 0 in one three-second press;
- the TV came on and the music kept playing under it;
- a "paused it for the TV" latch also took OK and the volume keys, so the paused music could not be
  resumed from the only interface in the room.

`tools/test.py` could not help: it ran the upstream SDK's demo classes, which this repository does
not ship, so it failed with a missing class whatever changed.

## Decision

`KeyRouter.route(KeyEvent, RouterState) -> RouteDecision` holds the entire policy:

- no Android imports, no `PluginHost`, no I/O, no clock read (`nowMs` is supplied in the state);
- `RouterState` is a plain snapshot of booleans, strings and the guard timestamps the rules compare;
- `RouteDecision` is a value with a `Kind` (ACT / PASS / REFUSED / THROTTLED / IGNORED), a `Channel`,
  the action label the reading has always used, and any payload (direction, key code, reason).

`BleTvRemotePlugin` keeps every side effect: it builds the snapshot, calls `route`, copies the guard
timestamps back, and carries out the decision in one `apply(decision)` switch. The class got smaller,
not larger.

## Consequences

- Every rule has a test named after its incident; `tools/test.py` runs them in seconds with no
  device.
- The three "answers" of a press (accepted tick, refused thud, silence) are now properties of the
  decision, not of string matching on the action label. Before, a guard was detected by looking for
  `"guard"` in a string — which is how a new action could be silent by accident.
- Adding a rule means adding a case to a pure function and a test beside it. Adding a side effect
  means adding a `Channel`.
- The snapshot must be kept honest: a field the router needs but the plugin does not fill in reads
  as its default. `Fixture` + the effect tests catch the common cases (TV state, music state, voice
  state, webhook presence).
- Refusals are now logged with their reason. That is a deliberate, small behaviour change: a guarded
  press used to be silent in the log, which made "the guard fired" indistinguishable from "the press
  never arrived".
