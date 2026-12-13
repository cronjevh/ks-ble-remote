#!/usr/bin/env python3
"""Tests for the gates themselves (tools/check.py).

A gate is only worth what it catches. This runs the real `tools/check.py` against a copy of this
repository with one defect injected per case, and asserts that it fails, and against the untouched
copy, and asserts that it passes. Every case here was a real blind spot found by review: a reading
published under a camelCase key, a duplicate setting, an unknown setting type, a private address in
a doc, a private hostname, credentials in a URL, a call site the parser cannot read, a channel with
no effect, and a local address that exists only in git history.

Nothing here needs a device, a network or Android. Exit status is non-zero on the first failure.
"""
import json
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXCLUDE = {".git", "dist", "artifacts", ".deps", "__pycache__", "sdk"}


def copy_repo(destination):
    shutil.copytree(
        ROOT, destination,
        ignore=shutil.ignore_patterns(*EXCLUDE),
    )
    run(["git", "init", "-q"], destination)
    run(["git", "add", "-A"], destination)
    run(["git", "-c", "user.email=t@example.com", "-c", "user.name=t", "commit", "-qm", "base"], destination)


def run(args, cwd):
    return subprocess.run(args, cwd=cwd, capture_output=True, text=True)


def check(work):
    return run([sys.executable, "tools/check.py"], work)


def edit(path, old, new):
    text = path.read_text()
    if old not in text:
        raise SystemExit(f"fixture out of date: {old[:60]!r} not in {path}")
    path.write_text(text.replace(old, new, 1))


def case_baseline(work):
    return "untouched copy passes", check(work), True


def case_camel_case_reading(work):
    plugin = work / "src/me/jxl/kiosk/plugins/bleremote/BleTvRemotePlugin.java"
    edit(plugin, 'publishText("turn_gate", "Turn mute", turnGate);',
         'publishText("turnGate", "Turn mute", turnGate);')
    manifest = json.loads((work / "kiosk-satellite-plugin.json").read_text())
    for group in manifest["groups"]:
        if "readings" in group:
            group["readings"] = [r for r in group["readings"] if r != "text_sensor.turn_gate"]
    (work / "kiosk-satellite-plugin.json").write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    return "an undeclared camelCase reading is caught", check(work), False


def case_duplicate_setting(work):
    manifest_path = work / "kiosk-satellite-plugin.json"
    manifest = json.loads(manifest_path.read_text())
    manifest["settings"].append(dict(manifest["settings"][0]))
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    return "a duplicate setting is caught", check(work), False


def case_unknown_setting_type(work):
    manifest_path = work / "kiosk-satellite-plugin.json"
    manifest = json.loads(manifest_path.read_text())
    manifest["settings"][0]["type"] = "booleon"
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    return "an unknown setting type is caught", check(work), False


def case_unparsable_call_site(work):
    plugin = work / "src/me/jxl/kiosk/plugins/bleremote/BleTvRemotePlugin.java"
    edit(plugin, 'publishText("turn_gate", "Turn mute", turnGate);',
         'publishText(turnGateKey(), "Turn mute", turnGate);')
    return "a reading published through an unreadable call site is caught", check(work), False


def case_over_the_host_cap(work):
    sys.path.insert(0, str(ROOT / "tools"))
    from check import HOST_CAP_SETTINGS

    manifest_path = work / "kiosk-satellite-plugin.json"
    manifest = json.loads(manifest_path.read_text())
    # Pad to exactly one over the cap, whatever the manifest currently holds: a fixed "+1 setting"
    # would stop testing anything the day the manifest drops a setting of its own.
    for index in range(len(manifest["settings"]), HOST_CAP_SETTINGS + 1):
        manifest["settings"].append(dict(manifest["settings"][0], key=f"padding{index}"))
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    return f"a manifest past the host's {HOST_CAP_SETTINGS}-setting cap is caught", check(work), False


def case_channel_without_effect(work):
    plugin = work / "src/me/jxl/kiosk/plugins/bleremote/BleTvRemotePlugin.java"
    edit(plugin, '''            case TV_BOOKMARK:
                postKeyJson("{\\"type\\":\\"bookmark\\"}");
                break;
''', "")
    return "a route channel with no effect is caught", check(work), False


# The samples below are assembled from fragments on purpose: this file is inside the tree the
# scanner reads, and a scanner cannot tell an example from a leak. Writing the pattern out in one
# piece here would make the gate fail on its own test.
def case_private_ip_in_doc(work):
    doc = work / "docs/testing.md"
    address = "192." + "168." + "1." + "10"
    doc.write_text(doc.read_text() + "\nSee http://" + address + ":2324 for the admin API.\n")
    return "a private address in a doc is caught", check(work), False


def case_private_hostname(work):
    doc = work / "docs/testing.md"
    host = "kiosk-show" + "." + "lan"
    doc.write_text(doc.read_text() + "\nThe kiosk answers on " + host + ":2324.\n")
    return "a private hostname is caught", check(work), False


def case_url_with_credentials(work):
    doc = work / "docs/testing.md"
    url = "https://" + "admin" + ":" + "not-a-real-password" + "@" + "example.test/api"
    doc.write_text(doc.read_text() + "\nTry " + url + ".\n")
    return "credentials in a URL are caught", check(work), False


def case_local_address_only_in_history(work):
    doc = work / "docs/testing.md"
    address = "10." + "1." + "2." + "3"
    doc.write_text(doc.read_text() + "\nRun it against " + address + " today.\n")
    run(["git", "-c", "user.email=t@example.com", "-c", "user.name=t", "commit", "-qam", "leak"], work)
    # Remove it from the tree: the tip is clean, the history is not. Only the history scan can see it.
    doc.write_text(doc.read_text().replace("Run it against " + address + " today.\n", ""))
    run(["git", "-c", "user.email=t@example.com", "-c", "user.name=t", "commit", "-qam", "clean"], work)
    return "a local address that survives only in history is caught", check(work), False


def case_dispatch_survives_refactor(work):
    plugin = work / "src/me/jxl/kiosk/plugins/bleremote/BleTvRemotePlugin.java"
    edit(plugin, "public synchronized void execute(", "public void execute(")
    return "the command check still finds the dispatch after a signature change", check(work), True


CASES = [
    case_baseline,
    case_camel_case_reading,
    case_duplicate_setting,
    case_unknown_setting_type,
    case_unparsable_call_site,
    case_over_the_host_cap,
    case_channel_without_effect,
    case_private_ip_in_doc,
    case_private_hostname,
    case_url_with_credentials,
    case_local_address_only_in_history,
    case_dispatch_survives_refactor,
]


def main():
    base = Path(tempfile.mkdtemp(prefix="ks-gates-base-"))
    copy_repo(base / "repo")
    failures = 0
    print("gate self-tests")
    for case in CASES:
        work = Path(tempfile.mkdtemp(prefix="ks-gates-case-")) / "repo"
        shutil.copytree(base / "repo", work, symlinks=True)
        try:
            label, result, expect_pass = case(work)
        except SystemExit as error:
            print(f"  FAIL  {case.__name__}: {error}")
            failures += 1
            continue
        ok = (result.returncode == 0) == expect_pass
        detail = "exit " + str(result.returncode)
        if ok:
            print(f"  PASS  {label} — {detail}")
        else:
            failures += 1
            tail = [line for line in (result.stdout + result.stderr).splitlines() if "FAIL" in line][:2]
            print(f"  FAIL  {label} — {detail} {'; '.join(tail)}")
        shutil.rmtree(work.parent, ignore_errors=True)
    shutil.rmtree(base, ignore_errors=True)
    if failures:
        print(f"\ngate self-tests: FAILED ({failures} of {len(CASES)})")
        return 1
    print(f"\ngate self-tests: OK ({len(CASES)} cases)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
