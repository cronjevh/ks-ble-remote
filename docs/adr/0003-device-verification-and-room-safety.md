# 0003 — Device verification is silent by default, and the room is restored

Date: 2026-12-13
Status: accepted

## Context

The device under test is a wall-mounted Echo Show in a shared room. Every earlier
verification strategy had the same flaw: it changed something and relied on somebody remembering to
change it back.

- A volume hold was proved by holding the key. It left the media fader at 0, and what was found was
  silence rather than a test result.
- A pause was "proved" by sampling the player once. Music Assistant reported `playing` 2.4 s after a
  pause had landed, so one window published "pause FAILED" for a working pause — a new bug in place of
  the old one.
- `adb shell input keyevent` was treated as one key event. On this Show it emits key-code and
  scan-code variants plus repeats seconds later: one press stepped the volume six times.

## Decision

`tools/verify_device.py` is the only sanctioned path, and it is silent unless told otherwise:

- `preflight` captures the *restorable* state to a JSON snapshot before anything else
  (`artifacts/device-snapshot-*.json`, gitignored): media volume, master volume, TV power, silence
  switch, music reading;
- `safe` is the default posture and changes nothing audible: readings, plugin log lines, the turn
  scripts run against a set that is off, `getVolume`/`sendspinStatus` snapshots. When the set is on it
  refuses to exercise the mute at all and says so;
- `audible` refuses to run without `--confirm-audible`, prints exactly what will be heard and for how
  long, then plays the three key sounds once;
- `restore <snapshot>` puts every restorable value back and **re-reads** to prove it, failing if a
  value did not return.

Verification is ordered cheapest-first in `docs/device-verification.md`: readings → log lines →
entity/state reads → `dumpsys audio` → by ear last.

## Consequences

- Proving a change no longer costs anyone their music, and a test cannot leave the room silent.
- A confirmation window is sized to the slowest hop in the path, and a slow confirmation is published
  as its own state (`requested`, `paused`, `STILL PLAYING`) instead of being read as failure. Since
  0.3.22 the only confirmation left is the turn mute; the TV-on pause moved to Home Assistant and
  carries the same rule there (wait for the player to say paused, ask once more, notify on failure).
- Anything that must be exact is driven by the plugin's own command (`testTurnMute`, `testClick`),
  never by a synthesized key event.
- `safe` cannot prove a sound, an IR code or what the set actually did. Those need the opt-in run and
  the occupant's agreement — and the result is graded by ear, which no reading can replace.
