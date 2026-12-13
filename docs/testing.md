# Testing

Three suites, one command: `make check` runs them in order and stops on the first failure.

| Suite | What it proves | Cost |
| --- | --- | --- |
| `tools/test.py` → `tests/` (JUnit 5) | The routing decision and the commands the plugin issues | seconds, no device |
| `tools/lint.py` | Our sources compile with `-Xlint:all -Werror`; tools are syntactically valid | seconds |
| `tools/check.py` | The manifest agrees with the code, the asset/zip budget holds, nothing secret or local would be committed — secrets and local details, in the tree, in every commit and in every commit message | seconds |
| `tools/test_gates.py` | The gates actually fail on a defect: one injected case per check, plus the untouched tree passing | ~30 s |
| `tools/verify_device.py safe` | The live Show runs the new version and its readings are consistent | a few seconds, silent |
| `tools/verify_device.py audible` | The sounds differ, by ear | opt-in per run |

## The unit tests

```
python3 tools/test.py        # compile sdk/src + src + tests/, run every test under tests/
```

The JUnit console jar is pinned by version **and** sha256 in `tools/test.py` and fetched into the
gitignored `tools/.deps/` on first use. A checksum mismatch is a hard failure; nothing upgrades
silently. `make clean-deps` drops it so the next run re-downloads and re-verifies.

The upstream SDK ships demo plugins (`HelloWorldTest` and friends) that this repository does not
have. The old `tools/test.py` ran them anyway and failed with a missing class no matter what
changed, so it was the seam where our own tests belong. That dependency is gone.

### What the fake host can and cannot prove

`FakePluginHost` records `executeCommand`, `haCall`, `fireTrigger`, `runAction`,
`publishTextSensor` and can answer any command from canned data, including a delay. That proves:

- which command was issued, with which arguments, in which order;
- what the plugin published as a reading, and whether it claimed an outcome or only a request
  (the TV-on pause that motivated this moved to Home Assistant in 0.3.22);
- that a refusal or a throttle happened instead of a silent drop.

It **cannot** prove that Kiosk Satellite, Home Assistant, the TV or the speaker acts on any of it. A
fake host agreeing with the plugin is two halves of one assumption. Anything that ends on the set,
in the room or in Home Assistant has to be graded on the device — `docs/device-verification.md`.

### Naming

Tests are named after the incident or the requirement, never after the method they call. The test
that guards the hold ramp is called `a_hold_ramps_the_fader_at_most_one_step_per_gap` because the
incident was a hold that took the fader to zero; six months later the name is the only thing that
explains why the constant exists.

## The one harness fact that invalidates everything else

`adb shell input keyevent` on this class of device emits key-code **and** scan-code variants of one press,
then further repeats seconds apart. A single `adb` press is not a single key event: one
`input keyevent 25` stepped the volume six times (−30%). Read the plugin log's `(N presses)` counter
to see what actually arrived, and where one action must be exact, use the plugin's own command
(`testTurnMute`, `testClick`) instead of a synthesized key.

## Manual device checks

`docs/device-verification.md` orders them cheapest-first. The short version: readings → log lines →
entity/state reads → `dumpsys audio` → by ear last, and never a change you cannot undo in the same
run.
