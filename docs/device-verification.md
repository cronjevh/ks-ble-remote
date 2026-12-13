# Device verification

The device is in a room where people live. This is the checklist a change must satisfy before it is
called done, ordered **cheapest and least intrusive first**. Stop at the first step that
answers the question; do not jump to the expensive ones because they feel more like proof.

## 0. Before anything

- `python3 tools/verify_device.py --host http://<show-ip>:2324 preflight` — device reachable,
  installed version, `running`, `error`, and the restorable state written to `artifacts/device-snapshot-<stamp>.json`
  (media volume, master volume, TV power, silence switch).
- Ask the room if the next step makes a sound, stops playback or changes the screen. A text request
  is not exempt: an audible test is a decision the occupant makes, per run.

## 1. Readings — the cheapest live probe

```
python3 tools/verify_device.py readings
```

`getPluginReadings` as key=value. A reading that looks wrong is not proof the behaviour is wrong (and
the reverse): check it against the command behind it. A reading declared in the manifest can read
`none` before the plugin has published anything.

## 2. Log lines

```
python3 tools/verify_device.py safe        # prints the plugin's recent lines at the end
```

The plugin tag is `plugin:ble-tv-remote`. The key rule from the device: the log ring is minutes long
under the `motion` tag, so fetch it in the same run as the diagnosis. A window that has rotated out is
**unprovable** — say so instead of inferring from entity state.

## 3. Entity and state reads

- TV power and the silence switch: the plugin's own readings carry `entity = state`; the live value
  comes from `haPluginReadEntity {entityId}` (`getHaEntityState` is a plugin host command and 400s
  through the admin API).
- Home Assistant script proof: `script.ks_tv_turn_mute.last_triggered` moves when the script ran. Set
  `HA_URL`/`HA_TOKEN` for `verify_device.py safe` to read it; without them the script's own record is
  reported as **unproven**, not assumed.
- History beats the ring for a volume or setting change:
  `GET /api/history/period/<ISO start>?filter_entity_id=number.<ks>_media_volume&minimal_response`
  keeps the whole ramp with second-level timestamps, which is how a runaway step (many monotonic
  changes in one second) is told apart from a person pressing the remote.

## 4. Audio dump — for the sounds

```
adb connect <show-ip>:5555
adb shell dumpsys audio | grep 'player piid'
```

One `state:started` per play, and the `uid/pid` says whose pool played: the system effect pool is
`piid:15 uid 1000`, the plugin's own SoundPool is Kiosk Satellite's pid. `dumpsys` cannot say *which*
sample played — only that something played.

## 5. By ear, last

Only with the room's agreement, and only once per change:

```
python3 tools/verify_device.py audible --confirm-audible
```

Three sounds, one at a time: the accepted tick (short), the refused thud (low, double), the thinking
cue (soft two-tone fall). They must be tellable apart; if the people in the room cannot tell them
apart, the feature has failed even though every reading is green.

## Finishing

- Restore what you changed: `python3 tools/verify_device.py restore <snapshot>`, which re-reads every
  value and fails if one did not come back.
- Report the checks you ran with their output, and name the ones you could not run. A gate that
  could not run is a gap, never a pass.

## Things that invalidate a device verdict

- One `adb shell input keyevent` is **not** one key event: this Show emits key-code and scan-code
  variants plus repeats seconds later. Count the plugin log's `(N presses)`.
- A plugin install restarts Kiosk Satellite — wake word gone, playback stopped. One install per
  change batch.
- A 200 from an admin command proves acceptance, not effect. Read the state back.
- Someone else presses the remote while you test: a stray `tv-mode` or `music-pause` line in the
  window is them, not the code.
