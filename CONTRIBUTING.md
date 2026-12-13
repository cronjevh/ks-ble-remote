# Contributing

The rules live in [`AGENTS.md`](AGENTS.md) — read it first; it is the contract, not a summary. What
follows is the shape of a change.

## The loop

1. Branch from `main`: `git checkout -b feature/<slug>`.
2. Write the test first. Name it after the incident or the requirement, not after the method.
   Confirm it fails for the right reason: `python3 tools/test.py`.
3. Make it pass. Keep the routing decision in `KeyRouter`; keep the side effects in
   `BleTvRemotePlugin`.
4. `make check` — tests, the gate self-tests, lint, manifest/asset/secret/history checks, build.
   Non-zero stops you here.
5. Bump `version` in `kiosk-satellite-plugin.json` and add the `CHANGELOG.md` entry **in the same
   commit** as the behaviour.
6. If the change is observable on the device, run `make device-safe` and paste the output. Anything
   audible needs the occupant's agreement, a `--confirm-audible` run, and the room state restored.
7. Open the PR with the template filled in. CI must be green before merge.

## Pull request checklist

- [ ] The test fails before the change and passes after — both outputs pasted.
- [ ] `make check` output pasted (or: "CI run <link>", with the same targets).
- [ ] Every claim is labelled **proven** (command + output) or **inferred**.
- [ ] Device evidence attached when the behaviour is visible on the Show
      (`verify_device.py install` + `readings` + `safe`), or a sentence saying why it was not run.
- [ ] Room state restored: volume, playback, screen, switches — re-read, not assumed.
- [ ] Version bumped in the manifest and a `CHANGELOG.md` entry added in the same commit.
- [ ] `tools/check.py` green: manifest ↔ code, assets, zip size, secret scan.
- [ ] Docs updated where behaviour or workflow changed: `docs/` here (plus `CHANGELOG.md`).

## What not to do

- Do not rewrite the plugin to make a test easier. Extract, do not restructure.
- Do not commit `artifacts/`, a `dist/` zip, or anything with a webhook id, token or password in it.
- Do not install the plugin on a live device to "see if it works" without saying so first: the
  install restarts the app and stops playback.
- Do not put a device address, hostname, live entity id, personal name or home path in the repo. It
  is public; `tools/check.py` fails on private IPs and home directories.
- Do not merge with a red or missing gate.
