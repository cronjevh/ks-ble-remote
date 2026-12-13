<!--
Read AGENTS.md before filling this in. A checklist item is either true with evidence pasted, or it
says why it could not be done. "Should work" is not an answer.
-->

## What changes

<!-- One paragraph: the behaviour, not the diff. Link the incident or requirement it answers. -->

## Why

<!-- What went wrong (or what is wanted), and what the change does about it. -->

## Checklist

- [ ] **Test first.** The new test fails before the change and passes after — both outputs pasted
      below.
- [ ] **`make check`** passes (tests, lint, manifest/asset/secret checks, build). Output pasted
      below, or a CI link that runs the same targets.
- [ ] **Every claim is labelled** *proven* (command + output) or *inferred*.
- [ ] **Device evidence**, if the behaviour is visible on the Show: `verify_device.py install`,
      `readings`, `safe` output attached — or a sentence saying why it was not run.
- [ ] **Room state restored**: volume, playback, screen, switches. Re-read after the run, not assumed.
      Snapshot path: `artifacts/device-snapshot-*.json`.
- [ ] **Version bumped** in `kiosk-satellite-plugin.json` **and** a `CHANGELOG.md` entry, in the same
      commit as the behaviour.
- [ ] **Manifest ↔ code cross-check green** (`tools/check.py`): readings, `runAction` settings,
      trigger ids, commands, secret defaults.
- [ ] **Docs updated** where behaviour or workflow changed: `docs/` here and `CHANGELOG.md`.
- [ ] **Nothing local in the diff**: no device address, hostname, live entity id, personal name or
      home directory path. This repository is public.

## Failing-before / passing-after

```
# before (test name, failure)
```

```
# after (same test, green)
```

## `make check`

```
```

## Device evidence

```
# verify_device.py preflight / install / readings / safe
```

## Limits

<!-- What this change does NOT prove, and what would prove it. Name any gate that could not run. -->
