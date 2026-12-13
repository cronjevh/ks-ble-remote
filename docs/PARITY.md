# VACA parity (plugin 0.3.23)

Generic key-routing table for `ble-tv-remote` on stock Kiosk Satellite. No APK change.
Webhook IDs are **never** shipped in source or ZIP — configure as plugin secrets or automate on
HA event `vaca_tv_remote`.

## VACA reference map

| Key | TV on (VACA) | TV off (VACA) | Webhook / call |
| --- | --- | --- | --- |
| `VOLUME_UP` / `VOLUME_DOWN` | Volume webhook `{direction}`; 250 ms throttle | Kiosk master volume (`ksVolumeWhenIdle`); the Echo only when that is off | `POST /api/webhook/{TV_VOL}` |
| `VOLUME_MUTE` / `MUTE` / `UNKNOWN` scan 145 | Key webhook `{type:mute}`; 3 s guard | Echo mute | `POST /api/webhook/{TV_KEY}` |
| `CHANNEL_UP` / `CHANNEL_DOWN` | `{type:channel,direction}` | Pass | key webhook |
| `DPAD_*` | `{type:dpad,direction}` | Pass | key webhook |
| `DPAD_CENTER` / `ENTER` | `{type:ok}` | Pass | key webhook |
| `BACK` | `{type:prev_channel}` | Pass | key webhook |
| `TV_POWER` / `INSERT` / `UNKNOWN` scan 427 | `{type:tv_mode}`; 12 s guard | Same | key webhook |
| `BOOKMARK` | `{type:bookmark}` | Same | key webhook |
| Other remote keys | `{type:unknown_key,code}` | n/a | key webhook |
| `SEARCH` | Always voice wake | Same | local wake / turn |
| Voice turn + silence switch on | Mute via turn webhook then unmute | — | `POST /api/webhook/{TV_TURN}` |
| TV-off d-pad | — | View Assist `history.pushState` ring (house APK) | WebView JS (not in plugin SDK) |

## Plugin implementation (0.3.23)

| Key | TV on (plugin) | TV off (plugin) | Exact call | Gating |
| --- | --- | --- | --- | --- |
| Volume ± | `tv-volume-up/down` | `ks-volume-up/down` (music playing: `music-volume-*`) | Volume webhook `{direction}` **or** event `vaca_tv_remote` | TV on + `tvOnRouting`; **200 ms** hold |
| Mute | `tv-mute` | `echo-mute` | Key webhook `{type:mute}` **or** event; 3 s guard | TV on |
| Channel ± | `tv-channel-*` | `pass-channel` | `{type:channel,direction}` **or** event | TV on |
| D-pad | `tv-nav-*` if active app matches `tvNavApps` (IR via `script.tv_assist_send`); else `tv-dpad-*` | Compass `fireTrigger` / `runAction` | IR arrows **or** `{type:dpad,direction}` | TV on + `activeAppEntity` / else picker |
| OK / Enter | Intercom remap first; else `tv-nav-ok` (IR) or `tv-ok` | Compass center | IR `ok` **or** `{type:ok}` | TV on vs off |
| Back | `tv-nav-back` (IR) if nav app; else `tv-prev-channel` | `echo-back` | IR `back` **or** `{type:prev_channel}` | TV on |
| TV power / Insert / scan 427 | `tv-mode` | `tv-mode` | `{type:tv_mode}`; 12 s guard | Always |
| Bookmark | `tv-bookmark` | `tv-bookmark` | `{type:bookmark}` | Always |
| Search / voice | `voice` (+ optional turn mute) | same | `openKioskLink(ks://voice)` | Always |
| Home | `unknown_key` if delivered | `pass-home` | Same as VACA unknown | TV on |
| Menu / Info / Guide / colours | `unknown_key` | pass | Key webhook / event | TV on |

## Plugin limits (closest substitute)

| VACA / house behaviour | Why not in plugin | Closest substitute |
| --- | --- | --- |
| Swallow / claim keys | `device.key` is passive | Enable **Kiosk Mode** + **Disable volume buttons** (`kiosk.enabled` and `kiosk.disable_volume`) |
| Bake webhook IDs | Secrets must not ship | Secret settings + auto-discover + `vaca_tv_remote` |
| Assume-on window / stop music | Needs local media control | HA automation on power / event |
| True silence DSP | No PCM in SDK | Optional turn webhook mute |
| View Assist `history.pushState` ring | No `evaluateJavascript` | **Compass absolute jumps** |
| System HOME / power keys | Often not reported to plugins | `unknown_key` / `tv_mode` only if HID delivers them |

## Settings checklist

1. `tvPowerEntity` — your TV-on binary sensor
2. `volumeWebhookId` / `keyWebhookId` (secrets) — or rely on `vaca_tv_remote`
3. Optional `turnWebhookId` + silence switch entity
4. Compass `dpad*Action` mappings for TV-off navigation
