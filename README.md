# ks-ble-remote

VACA-compatible **TV BLE Remote** plugin for **stock** [Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite).
No APK fork required.

**Version:** 0.3.6 · **Plugin id:** `ble-tv-remote` · **License:** Apache-2.0

Public repository: https://github.com/cronjevh/ks-ble-remote


## 0.3.6

When the TV is on and the optional **TV active app** sensor matches `tvNavApps` (default `plex`), D-pad arrows / OK / Back call `script.tv_assist_send` on `hisense_tv` (`up`/`down`/`left`/`right`/`ok`/`back`) instead of the channel-picker / `prev_channel` webhook path — so Plex (and similar apps) can be driven from the BLE remote.

## 0.3.5

Fix: stop firing undeclared `anyKey`/`home` triggers after they were removed from the manifest in 0.3.4. That mismatch made KS fail the plugin with `Unknown plugin trigger` on the first key, so SEARCH never reached `ks://voice`. `fireSafe` now also ignores `IllegalArgumentException`.

## Behaviour

Gate on a user-configured TV power entity (binary sensor). Optional turn-silence switch.
While the TV is **on**, volume/mute/channel/d-pad/OK/back/power/bookmark map to Home Assistant
webhooks (and HA event `vaca_tv_remote`). While **off**, d-pad maps to Compass absolute jumps;
volume/mute fall through to the Echo.

| Key | TV on | TV off |
| --- | --- | --- |
| `SEARCH` / voice | `ks://voice` (+ optional turn mute) | same |
| D-pad OK / center | **Intercom:** answer while ringing, hang up in call; else TV OK | **Intercom** same; else Compass center |
| Volume ± | Volume webhook `{direction}` + event `vaca_tv_remote` (hold ~200 ms) | Echo volume |
| Mute | Key webhook `{type:mute}` | Echo mute |
| Channel ± | `{type:channel,direction}` | pass |
| D-pad | Nav app (e.g. Plex): Hisense IR arrows; else `{type:dpad,direction}` (picker) | Compass absolute jump |
| OK / Enter | Intercom first; else nav app → IR `ok`; else `{type:ok}` | Intercom / Compass center |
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
3. Optional: set **TV active app sensor** (e.g. `sensor.hisense_vidaa_tv_active_app`) so Plex gets IR D-pad/OK/Back.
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
