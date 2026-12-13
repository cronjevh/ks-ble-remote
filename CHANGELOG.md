# Changelog

Every release bumps `version` in `kiosk-satellite-plugin.json` and adds its entry here **in the same
commit**, so the manifest, the notes and the tag cannot drift apart. Earlier history is in `git log`
and the README's release notes.

## 0.3.23

- **Reachability is per channel for action settings too.** The gate treated "some action setting is
  armed" as a way to reach the TV, so an install whose only armed action was a Compass or voice
  action passed the gate for `CHANNEL_UP` and then posted nothing, fired nothing and ran nothing —
  the silent press the gate exists to delete, arriving through its own escape hatch. The router now
  asks for the exact setting the channel would run, and the three channels that run no action
  (`TV_CHANNEL`, `TV_BOOKMARK`, `TV_UNKNOWN_KEY`) never count one.
- **`fireTriggers` is honoured on every path.** The TV paths fired their triggers with the setting
  off while the Compass path did not. Since 0.3.21 dropped the `tvDpad*Action` settings, that switch
  decided on its own whether a TV d-pad press had any configurable effect.
- **`RouterState.hasTvPowerEntity` is gone.** Nothing read it; ADR 0001 says an unused field in the
  snapshot is how a future rule reads the wrong source of truth, and it made one test's premise
  vacuous.
- `RouteDecision.throttled()` and `ignored()` no longer claim `muteForTurn`, which is a VOICE_START
  property.
- `tools/check.py` closes four holes an independent review reproduced: the history scan now applies
  the secret patterns as well as the local ones (`docs/testing.md` claimed it already did); the scan
  covers the whole tree even when files are staged (it used to return *only* the staged paths, which
  is the state `make check` runs in before a push); a command dispatched as `command.equals("x")` is
  read, not just `"x".equals(command)`; and a device `exportConfig` dump is recognised by its own
  field shapes, where before a real dump passed both scans. Four new gate self-tests cover each.
- Documentation caught up with the code: the manifest `description` no longer says the TV coming on
  pauses music, the README's behaviour table describes the music state and the kiosk master volume
  (it had no music row and still said TV-off volume goes to the Echo), `docs/PARITY.md` is dated
  0.3.23 instead of 0.3.2, and the README leads with the current release rather than 0.3.20's
  uninstallable one.
- Two tests no longer depend on the wall clock: the percent-payload test dropped a second press that
  was only throttled if the runner delivered it inside 500 ms, and the TV-on test's `elapsed < 250`
  bound is gone (the effect being present with no wait is the claim).

## 0.3.22

- **The TV coming on no longer pauses the music here; Home Assistant does it.** The plugin reports
  the TV state (`tv_power`) and nothing else; `automation.tv_on_pause_the_music` owns the pause, its
  retry and its failure notification. What to do about a set that just came on is a device decision,
  and every install has its own idea of what "the music" is — so it does not belong in a plugin that
  is meant for other people's houses. Gone with it: the `musicPauseOnTvOn` setting, the
  `testPauseMusic` command, the pause read-back ladder (7 polls x 700 ms) and the
  `[paused for TV]` / `[TV on, pause FAILED]` suffixes on the Music reading. Settings 50 -> 49,
  commands 7 -> 6.
- The consequence is stated as a test: with the music still playing, a press right after the TV
  comes on goes to the player until Home Assistant pauses it (`TvOnIsReportedNotActedOnTest`).

## 0.3.21

- **0.3.20 could not be installed, and this release fixes that.** Declaring the four TV d-pad action
  slots took the manifest to 54 settings; Kiosk Satellite's `PluginManifest.kt` caps a plugin at
  `MAX_SETTINGS = 50` and `installPlugin` answered `400 Too many settings` without staging it. The
  four declarations and the two `runActionSafe` calls that used them are gone — the `tvDpad*`
  triggers have covered the same press since 0.3.19, and no action slot ever had a value, so
  nothing that worked is lost. The manifest is back to exactly 50, the host's ceiling.
- `tools/check.py` now enforces the host's own caps (50 settings, 20 commands, 20 triggers, 20
  buttons, 20 display groups) with a gate self-test, so the next addition fails here instead of on
  the device after a restart.

## 0.3.20

- ~~The manifest now declares the four TV d-pad action slots.~~ Reverted in 0.3.21: it took the
  manifest past the host's 50-setting cap, so 0.3.20 was never installable. A TV-on d-pad press logs
  `Unknown action setting` for a slot nobody can fill; the `tvDpad*` trigger is the supported path.

## 0.3.19

- The TV-on pause check polls for ~5 s instead of giving up after 2.4 s. Sendspin pauses through
  Music Assistant and kept reporting `playing` for a moment after the pause had landed, so 0.3.18
  called a working pause a failure.

## 0.3.18

- The TV-on pause is verified. After pausing, the plugin reads the player back, pauses once more if
  it is still playing, and otherwise says so in the Music reading (`[TV on, pause FAILED]`). A pause
  that does not land used to look exactly like the set never asking.

## 0.3.17

- A hold on the volume key no longer runs the music to zero: music and kiosk steps are held to one
  per 500 ms, where they were 5% every 200 ms (three seconds took the fader to zero). TV volume keeps
  its own faster ramp.
- D-pad OK pauses playing music, keeps the **TV's** OK while the set is on, and resumes paused music
  with the TV off. The "paused for the TV" latch that made paused music unreachable from the remote
  is gone.
- The master-volume cache refreshes at most once per 10 s; adaptive volume was reading it every few
  seconds.

## 0.3.16

- The Sendspin player joins the remote: volume ± steps the music, D-pad ◀ ▶ skips, D-pad OK pauses
  and resumes, all ahead of the TV and Compass routing (`musicKeys`, `musicVolumeStep`).
- The TV coming on pauses the music (`musicPauseOnTvOn`, off → on edge only).
- Nothing playing with the TV off → volume ± moves the kiosk's own master volume
  (`ksVolumeWhenIdle`, `ksVolumeStep`).
- The turn mute calls `script.ks_tv_turn_mute` / `script.ks_tv_turn_unmute` directly, with the turn
  webhook as fallback; webhook failures now log their status.
- New readings **Music (now playing)**, **Kiosk master volume**, **Turn mute**; new commands
  `testTurnMute`, `testTurnUnmute`, `testPauseMusic`.
- Key sounds from the plugin's own SoundPool: an accepted tick, a refused thud, and a thinking cue
  on `voice.state = processing`.
