# ks-ble-remote

VACA-compatible **TV BLE Remote** plugin for **stock** [Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite).
No APK fork required.

**Version:** 0.3.23 · **Plugin id:** `ble-tv-remote` · **License:** Apache-2.0

Public repository: https://github.com/cronjevh/ks-ble-remote


## 0.3.23

- The reachability gate is per channel for action settings too. A single "something is armed" flag
  counted an armed Compass or voice action as a way to reach the TV, so an install whose only armed
  action was `compass*Action` passed the gate for `CHANNEL_UP` and then posted, fired and ran
  nothing.
- `fireTriggers` is honoured on every path. The TV paths fired their triggers with the setting off
  while the Compass path did not; since 0.3.21 dropped the `tvDpad*Action` settings, that switch
  alone decided whether a TV d-pad press had any configurable effect.
- `tools/check.py`: the history scan looks for secrets as well as addresses, the scan covers the
  whole tree even when files are staged, a command dispatched as `command.equals("x")` is read, and a
  device `exportConfig` dump is recognised. Four new gate self-tests cover those holes.

## 0.3.22

The TV coming on no longer pauses the music here: the plugin publishes `tv_power` and leaves the
pause to a Home Assistant automation (`musicPauseOnTvOn` and `testPauseMusic` are gone). What to do
about a set that just came on is a device decision, and not this plugin's to make.

## 0.3.21

**0.3.20 could not be installed** — it declared four `tvDpad*Action` settings, taking the manifest to
54 against the host's cap of 50 (`PluginManifest.kt`), so `installPlugin` answered
`400 Too many settings`. Those declarations are gone; the `tvDpad*` triggers carry the same press and
have since 0.3.19. `tools/check.py` now enforces the host's caps.

## 0.3.20

Superseded by 0.3.21: the four TV d-pad action slots it declared are not available, because the host
caps a manifest at 50 settings.

## 0.3.19

The pause check polls for ~5 s instead of giving up after 2.4 s: Sendspin pauses through Music
Assistant and reported "still playing" for a moment after the pause had landed, so 0.3.18 called a
working pause a failure.

## 0.3.18

Requirement 1 made to hold: the TV-on pause is **verified**. After pausing, the plugin reads the
player back, pauses once more if it is still playing, and otherwise says so in the Music reading
(`[TV on, pause FAILED]`). A pause that does not land used to look exactly like the set never
asking.

## 0.3.17

A hold on the volume key no longer runs the music to zero, and a TV-on pause no longer strands
the music.

- Music and kiosk volume steps are held to one per 500 ms (they were 5% every 200 ms — a
  three-second hold took the fader to zero). TV volume keeps its own faster ramp.
- D-pad OK pauses playing music, keeps the **TV's** OK while the set is on, and resumes paused
  music when the TV is off. The "paused for the TV" latch that made paused music unreachable
  from the remote is gone.
- The master-volume cache refreshes at most once per 10 s; adaptive volume was making it read
  `getVolume` every few seconds.

## 0.3.16

The Sendspin player joins the remote, and the turn mute stops depending on a webhook id.

- **Music playing owns the remote.** Volume ± steps the music (default 5%, 200 ms hold gap),
  D-pad ◀ ▶ skips, D-pad OK pauses and resumes — all ahead of the TV and Compass routing.
  Settings: `musicKeys`, `musicVolumeStep`. Off, those keys keep their TV/Compass meanings.
- **The TV coming on pauses the music** — in Home Assistant, not here (removed from the plugin in
  0.3.22). The plugin publishes `tv_power`; an automation on that entity pauses the player you point
  it at. The set then owns the remote until the music is played again, so an OK after switch-on goes
  to the TV.
- **Nothing playing and the TV off → volume ± moves the kiosk's own master volume**
  (`ksVolumeWhenIdle`, `ksVolumeStep`). The old fall-through to the Echo was dead under
  *Disable volume buttons*.
- **The turn mute calls `script.ks_tv_turn_mute` / `script.ks_tv_turn_unmute`** directly, with the
  turn webhook as fallback. The scripts own the guards; the plugin only decides whether to ask.
  A drifted webhook id used to fail silently — webhook errors are now logged with their status.
- New readings: **Music (now playing)**, **Kiosk master volume**, **Turn mute**. New commands:
  `testTurnMute`, `testTurnUnmute`, `testPauseMusic` (this last one removed in 0.3.22 with the
  pause itself).

## 0.3.15

Fix the **Voice Satellite state** reading: a local named `voiceState` shadowed the field, so the
reading showed the last key label instead of `idle`/`listening`/`processing`/`responding`. The
state gate itself was correct.

## 0.3.7

The voice key now **cancels** as well as starts. While a turn is running the plugin
reads KS voice state (`listening`, `processing`, `responding`) and a press sends
`ks://voice/stop` — the same path as KS's stop word / *Stop the voice assistant* gesture
(`voiceCancel` → `VoiceAssistantRequest start=false`). That aborts the pipeline, so the
answer never reaches the speaker, and the kiosk's `start=false` closes the HA request, which
interrupts the Hermes turn server-side.

- Setting **Voice key stops a running turn** (`voiceToggleStop`, default on). Off restores the
  old "every press starts a turn" behaviour.
- A press within 1.2 s of a start counts as a stop even if KS has not published the new state yet.
- New reading **Voice Satellite state**, and the state is in the status line (`voice …`).
- Optional **Extra stop action** (`voiceStopAction`) for Gestures/HA extras.

Note: turn silence unmutes on the next `idle`, so a cancelled turn still unmutes the TV.

## 0.3.6

When the TV is on and the optional **TV active app** sensor matches `tvNavApps` (default `plex`), D-pad arrows / OK / Back call `script.tv_assist_send` on `hisense_tv` (`up`/`down`/`left`/`right`/`ok`/`back`) instead of the channel-picker / `prev_channel` webhook path — so Plex (and similar apps) can be driven from the BLE remote.

## 0.3.5

Fix: stop firing undeclared `anyKey`/`home` triggers after they were removed from the manifest in 0.3.4. That mismatch made KS fail the plugin with `Unknown plugin trigger` on the first key, so SEARCH never reached `ks://voice`. `fireSafe` now also ignores `IllegalArgumentException`.

## Behaviour

Gate on a user-configured TV power entity (binary sensor). Optional turn-silence switch.
Three states decide the routing, in this order: **music playing** (Sendspin) owns volume ±, D-pad
◀ ▶ and OK; the TV being **on** sends volume/mute/channel/d-pad/OK/back/power/bookmark to Home
Assistant webhooks (and HA event `vaca_tv_remote`); with neither, volume ± moves the kiosk's **own**
master volume (`ksVolumeWhenIdle`, default on) and d-pad maps to Compass absolute jumps. The Echo's
own volume is only moved when you turn `ksVolumeWhenIdle` off.

| Key | TV on | TV off |
| --- | --- | --- |
| `SEARCH` / voice | `ks://voice` (+ optional turn mute); while a turn runs → `ks://voice/stop` | same |
| D-pad OK / center | **Intercom:** answer while ringing, hang up in call; else TV OK | **Intercom** same; else Compass center |
| Volume ± | Music playing: Sendspin volume (one step per 500 ms); else the volume webhook `{direction}` + event `vaca_tv_remote` (hold ~200 ms) | Kiosk master volume (one step per 500 ms); the Echo only when `ksVolumeWhenIdle` is off |
| Mute | Key webhook `{type:mute}` | Echo mute |
| Channel ± | `{type:channel,direction}` | pass |
| D-pad | Music playing: ◀ ▶ skip the track; else nav app (e.g. Plex): Hisense IR arrows; else `{type:dpad,direction}` (picker) | Compass absolute jump |
| OK / Enter | Intercom first; music playing: pause; else nav app: IR `ok`; else `{type:ok}` | Intercom; else resumes the music; else Compass center |
| Back | Nav app → IR `back`; else `{type:prev_channel}` | Echo / KS back |
| TV power / Insert / scan 427 | `{type:tv_mode}` (12 s guard) | same |
| Bookmark | `{type:bookmark}` | same |
| Other keys | `{type:unknown_key,code}` | pass |

The plugin API is **passive** (cannot swallow keys). Enable **both** **Kiosk Mode** (`kiosk.enabled`) **and** **Disable volume buttons** (`kiosk.disable_volume`). The disable-volume flag alone does nothing while kiosk mode is off.

Webhook IDs are secret settings (empty by default). If empty, the plugin still fires HA event
**`vaca_tv_remote`** with the same payloads (plus `tv_power`).

## Setup

1. Install the release ZIP in Kiosk Satellite → Plugin Manager → enable the plugin.
2. Set **TV power entity** to your TV-on binary sensor.
3. Optional: set **TV active app sensor** (e.g. `sensor.example_tv_active_app`) so Plex gets IR D-pad/OK/Back.
4. Set **Volume webhook ID** and **Key webhook ID**, leave **Auto-discover** on, or automate on `vaca_tv_remote`.
5. Map **Compass (TV off)** d-pad actions to your Compass layout.
6. Optional: silence switch + **Turn-silence webhook ID**.

See [docs/PARITY.md](docs/PARITY.md) for the full VACA vs plugin key table.

## Build

Requires Android SDK (`ANDROID_HOME`) and Java 21+.

```bash
python3 tools/test.py
python3 tools/build.py --android-platform 35
# → dist/ble-tv-remote-<version>.zip
```

GitHub Actions builds and attaches assets when you publish a release tag (`v0.3.1`, …).

## Secrets policy

- Never commit webhook IDs, tokens, or HA credentials.
- Secret settings must default to `""` (enforced by the upstream community plugin checker).
- House-specific entity IDs are not baked in; configure them in the plugin UI.
