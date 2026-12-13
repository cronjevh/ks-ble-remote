# 0002 — The turn mute calls Home Assistant scripts, not a webhook

Date: 2026-12-13
Status: accepted

## Context

The voice key muted the TV for the duration of a turn by POSTing a webhook id into Home Assistant.
The guards for that mute (is assist mode live? is the set already off? is it already muted by
someone else? does the mute need undoing at the end?) live in Home Assistant, in
`script.ks_tv_turn_mute` / `script.ks_tv_turn_unmute`. The plugin had no way to see them.

Two failure shapes followed:

- A webhook id that drifted from Home Assistant answered 404 into a fire-and-forget
  `HttpURLConnection`. The press looked exactly like a broken feature, and a plugin's saved values —
  webhook ids included — are readable by no admin command, so the id could not even be inspected to
  rule it in or out.
- Re-deriving the guards in Java would have produced a second definition of the same policy, which
  drifts. Two copies of "is the set off" is two answers waiting to disagree.

## Decision

The plugin calls the script and lets the script refuse:

- `requestTurnMute()` sends `call_service {domain: script, service: ks_tv_turn_mute}` through
  `host.haCall`, which answers with the call's result;
- the webhook is the fallback, only when the script call itself fails, and its status is logged;
- the plugin publishes what it learned as the **Turn mute** reading (`turn mute ok`,
  `turn mute failed: …`, `skipped: the set is off`, `webhook mute`);
- both script names are settings (`turnMuteScript`, `turnUnmuteScript`).

Because the scripts own the guards, the call is idempotent and safe to prove with the set off: the
script logs `skipped: the set is off` and only its `last_triggered` moves. That is what
`verify_device.py safe` exercises — silently, in an occupied room.

## Consequences

- `testTurnMute` / `testTurnUnmute` are plugin commands, so the path can be proven without the remote
  and without sound.
- A wrong webhook id no longer hides the feature: the script answers, and a script failure is named in
  the reading and the log.
- The plugin remains ignorant of the policy: if Home Assistant decides the mute should not happen,
  nothing happens, and the plugin reports what the script said rather than its own guess.
- Unmute is asked for only when the plugin's own snapshot says the silence switch is on and the set is
  on (`onVoiceState` → `idle`). The script still refuses if its guards disagree; the plugin never
  forces it.
