# AGENTS.md — the contract for this repository

This is a Kiosk Satellite plugin for an Echo Show that people live with, in a room they are in. Every
rule below is here because an earlier version without it shipped three regressions that were found in
use before we found them: music that ramped to zero during a normal volume hold, music still playing under a TV
that had come on, and paused music that the remote could no longer resume.

Read this before changing a line. If a rule blocks you, say so in the pull request; do not work
around it quietly.

## Layout

| Path | What it is |
| --- | --- |
| `src/me/jxl/kiosk/plugins/bleremote/` | Plugin sources: `BleTvRemotePlugin.java` (effects), `KeyRouter.java` + `RouteDecision.java` + `RouterState.java` + `KeyEvent.java` (pure routing), `KeyClick.java` (sounds) |
| `tests/me/jxl/kiosk/plugins/bleremote/` | JUnit 5 tests, including `FakePluginHost` |
| `kiosk-satellite-plugin.json` | The manifest Kiosk Satellite validates: settings, readings, triggers, commands, version |
| `assets/` | Packaged samples and icon, resolved at runtime through `host.assetPath()` |
| `sdk/` | Vendored upstream SDK. Read it; do not "improve" it |
| `tools/` | `build.py`, `test.py`, `lint.py`, `check.py`, `verify_device.py` |
| `docs/` | `testing.md`, `device-verification.md`, `adr/`, `PARITY.md` |
| `artifacts/` | Local device snapshots and config dumps. **Gitignored, never committed** |

## Commands

```
make check                                                        # everything below, in order
python3 tools/test.py                                             # compile SDK + plugin + tests, run JUnit 5
python3 tools/lint.py                                             # javac -Xlint:all -Werror on our sources, python, shellcheck
python3 tools/check.py                                            # manifest <-> code, assets, zip size, secret scan
ANDROID_HOME=$HOME/Android/Sdk python3 tools/build.py --android-platform 35   # dist/ble-tv-remote-<version>.zip
python3 tools/verify_device.py preflight                          # device reachable, version, running, restorable state
python3 tools/verify_device.py readings                           # the cheap live probe
python3 tools/verify_device.py safe                               # silent device checks (default posture)
python3 tools/verify_device.py audible --confirm-audible          # the sounds: opt-in, per run, room agrees first
```

`make check` is the gate. It stops on the first failure and exits non-zero; CI runs the same targets.

## Branch, commit, release

- `main` is release-only. Work on `feature/<slug>`; open a pull request; a PR needs `make check`
  green and the checklist filled in (`.github/pull_request_template.md`).
- Conventional commits, imperative subject, body says **why** and labels every claim **proven**
  (with the command and its output) or **inferred**.
- The manifest `version` **and** a `CHANGELOG.md` entry move in the same commit as the behaviour.
  `tools/check.py` fails when they disagree.
- `main` is what the tag publishes: tag `v<version>` on a merged `main` kicks the release workflow,
  which re-runs every gate and uploads the zip.
- Do not rewrite published tags or history on `main`.

## Hard rules, and the failure that earned each

1. **No behaviour change without a test that fails before it and passes after.** Proven by
   `tools/test.py`; paste the two outputs in the PR. *Earned by:* every 0.3.x release up to 0.3.19
   shipped with zero tests, and three regressions reached the room.
2. **No audible or screen-changing device test without asking the occupant first, and no test may
   leave the room in a different state.** Restore volume, playback, screen and switches in the same
   run, then re-read to prove it. *Earned by:* a volume hold left the media fader at 0, and the silence was
   found instead of a test result.
3. **One plugin install per change batch.** Installing restarts Kiosk Satellite: the wake word drops,
   playback stops and every plugin session restarts. Batch your changes; do not install per tweak.
4. **A reading must never claim success it has not confirmed.** Publish *requested* and *confirmed*
   as different values (`requested (…)`, `paused (…)`, `STILL PLAYING (…)`). *Earned by:* a pause
   that "succeeded" while the music kept playing under the TV. That pause moved to Home Assistant in
   0.3.22 (`automation.tv_on_pause_the_music`) and the rule travels with it — the plugin now only
   publishes what it observes.
5. **Sampling a device state is not evidence of an event.** Verify transitions, not snapshots: poll
   the provider, size the window to the slowest hop, and re-ask once mid-way. *Earned by:* Sendspin
   reported `playing` for ~2.4 s after a pause had landed, and a 2.4 s window published
   "pause FAILED" for a working pause.
6. **Every claim in a PR or commit is labelled proven (command + output) or inferred.** No
   exceptions, including "it should work". *Earned by:* a commit message that asserted the old build
   still worked, which nobody had run.
7. **Secrets never enter the repo, logs or chat.** Name the environment variable
   (`KIOSK_ADMIN_PASS`), never the value. `artifacts/` holds `exportConfig` dumps with every secret
   in them and stays gitignored. `tools/check.py` scans what a commit would carry.
8. **A manifest change is a contract change.** Every reading you publish, every `runAction` setting,
   every trigger id you fire and every command you dispatch must be declared, or the host refuses
   the session. *Earned by:* 0.3.4 fired an undeclared trigger and Kiosk Satellite failed the whole
   session with "Unknown plugin trigger" before the voice key could start a turn; and by four
   `tvDpad*Action` settings that never existed, so every TV d-pad press logged
   "Unknown action setting".

## What is enforced, and what is only stated

A rule with no tooling behind it is a review rule, and saying so is part of the rule. This table is
kept honest by `tools/test_gates.py`, which injects a defect per gate and asserts it fails.

| Rule | Enforced by |
| --- | --- |
| Tests compile and pass; the suite is never empty | `tools/test.py` (`--fail-if-no-tests`, non-zero exit) |
| Our sources are warning-clean | `tools/lint.py` (`-Xlint:all -Werror`) |
| Manifest ↔ code: readings, settings, triggers, commands, channel coverage | `tools/check.py` |
| The manifest fits the host's caps (50 settings, 20 commands/triggers/buttons/groups) | `tools/check.py` |
| Every call site is a shape the check understands | `tools/check.py` (an unparsed call site fails) |
| Manifest structure: duplicate ids, setting types | `tools/check.py` |
| Version + CHANGELOG move with the behaviour | `tools/check.py` |
| No secrets, private addresses, hostnames or home paths — in the tree **or the history** | `tools/check.py` |
| Tag publishes only from a matching version on `main` | `.github/workflows/build.yml` |
| The gates themselves work | `tools/test_gates.py` |
| *Test fails before the change and passes after* | **review** — the PR checklist asks for both outputs |
| *A device test restores the room* | **partly** — `verify_device.py restore` proves the values it can; the audible run is a human check |
| *One plugin install per change batch* | **review** |
| *A reading never claims what it has not confirmed* | **review** — the effect tests grade `requested` vs `confirmed` |
| *Verify transitions, not snapshots* | **review** |
| *Every claim labelled proven or inferred* | **review** |

## Three assumptions that have already burned this project

1. **A percent-of-fader ramp is not an IR increment.** A TV volume hold sends one small IR increment
   per repeat; a music or kiosk step writes whole percent of a setting. Reusing the IR gap took the
   media level to zero inside one three-second hold. Rate-limit every press
   (`STEP_REPEAT_GAP_MS`), not only events that carry `repeat > 0` — a fast double tap ramps just as
   fast as a hold.
2. **Provider state propagates with latency.** A press right after "TV on" still reads the previous
   state, and a pause shows as `playing` for seconds. Poll until the slowest hop has had its say;
   never sample once and call it done.
3. **A latch invented to disambiguate keys strands the thing it paused.** The "paused it for the TV"
   latch also took OK and the volume keys, so the music could not be resumed from the only interface
   in the room. Prefer stateless precedence (music playing → music; set on → TV; paused with the set
   off → resume) and give any handoff an exit the person can press.

## Working on the device

This repository is **public**. No device address, hostname, entity id from a live install, personal
name or home directory path goes in it — not in code, docs, commit messages or a pull request. The
admin host is a flag, the password is an environment variable, and an example entity is
`sensor.example_tv_active_app`, not somebody's real one.

- The admin API is `http://<show-ip>:2324`; the address is configuration, never a default in the
  code (`--host` or `KIOSK_ADMIN_URL`). The password comes from `KIOSK_ADMIN_PASS`. Log in per batch;
  tokens go stale.
- `tools/verify_device.py` is the only sanctioned path. `safe` (silent) is the default; `audible` is
  opt-in per run and refuses without `--confirm-audible`.
- Grade from cheapest to most intrusive: readings → log lines → entity/state reads → `dumpsys audio`
  → by ear last. `docs/device-verification.md` has the checklist.
- `adb shell input keyevent` on this Show emits key-code *and* scan-code variants plus repeats
  seconds later, so one adb press is not one key event. Count presses in the plugin log, or use the
  plugin's own command.

## When something is wrong

- A reading that looks wrong is not proof the behaviour is wrong (and vice versa): check the reading
  against the command behind it before filing anything.
- A rotated-out log window is reported as **unprovable**, never inferred from entity state.
- If a gate could not run, say which one and why. Never paper over it.
