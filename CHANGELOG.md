# Changelog

Every release bumps `version` in `kiosk-satellite-plugin.json` and adds its entry here **in the same
commit**, so the manifest, the notes and the tag cannot drift apart. Earlier history is in `git log`
and the README's release notes.

## 0.3.20

- The manifest now declares the four TV d-pad action slots (`tvDpadUpAction`, `tvDpadDownAction`,
  `tvDpadLeftAction`, `tvDpadRightAction`). The plugin has always run them on a TV-on d-pad press,
  but they were never declared, so every such press logged `Unknown action setting` and no choice
  could be saved into them. Found by `tools/check.py` (manifest ↔ code cross-check) — not by a
  complaint, which is the point of the gate.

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
