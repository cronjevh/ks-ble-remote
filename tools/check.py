#!/usr/bin/env python3
"""Static gates: the manifest against the code, the asset budget, and a secret scan.

These are the checks that would have caught 0.3.4 — a plugin that fired a trigger its manifest did
not declare, which made Kiosk Satellite fail the whole session ("Unknown plugin trigger") before the
voice key could start a turn. The manifest is the contract the host validates, so a mismatch between
it and the Java is a build error here, not a discovery on a live device.

Exit status is non-zero on any failure. Nothing in here needs a device, a network or Android.
"""
import json
import re
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "kiosk-satellite-plugin.json"
PLUGIN_SRC = ROOT / "src"
MAX_PACKAGE_BYTES = 4 * 1024 * 1024
MAX_PACKAGE_FILES = 512

failures = []
checks = 0


def ok(label, detail=""):
    global checks
    checks += 1
    print(f"  PASS  {label}" + (f" — {detail}" if detail else ""))


def fail(label, detail):
    global checks
    checks += 1
    failures.append(f"{label}: {detail}")
    print(f"  FAIL  {label} — {detail}")


def java_sources():
    return sorted(PLUGIN_SRC.rglob("*.java"))


def java_text():
    return "\n".join(path.read_text(encoding="utf-8") for path in java_sources())


def literals(text, pattern):
    return set(re.findall(pattern, text))


# Which capitalised directions the code can actually build for a given prefix. Keyed by the literal
# prefix, because "tvVolume" + Up is a thing and "tvVolume" + Left is not; an unknown prefix is a
# failure rather than a guess, so a new dynamic id cannot slip past the cross-check.
DIRECTION_SETS = {
    "tvVolume": ("Up", "Down"),
    "tvDpad": ("Up", "Down", "Left", "Right"),
    "dpad": ("Up", "Down", "Left", "Right"),
}


def called_ids(text, call, declared, label, unresolved):
    """Ids passed to `call("...")`, including the ones built with KeyRouter.capitalize(...)."""
    ids = set(re.findall(rf'{call}\(\s*"([A-Za-z0-9_]+)"\s*\)', text))
    with_suffix = re.findall(
        rf'{call}\(\s*"([A-Za-z0-9_]+)"\s*\+\s*KeyRouter\.capitalize\([^)]*\)\s*\+\s*"([A-Za-z0-9_]*)"\s*\)',
        text,
    )
    without_suffix = re.findall(
        rf'{call}\(\s*"([A-Za-z0-9_]+)"\s*\+\s*KeyRouter\.capitalize\([^)]*\)\s*\)',
        text,
    )
    for prefix, suffix in with_suffix:
        directions = DIRECTION_SETS.get(prefix)
        if directions is None:
            unresolved.append(f"{label}: {prefix}")
            continue
        ids |= {prefix + direction + suffix for direction in directions}
    for prefix in without_suffix:
        directions = DIRECTION_SETS.get(prefix)
        if directions is None:
            unresolved.append(f"{label}: {prefix}")
            continue
        ids |= {prefix + direction for direction in directions}
    return ids


# ---- manifest ----------------------------------------------------------------

def load_manifest():
    try:
        return json.loads(MANIFEST.read_text(encoding="utf-8"))
    except Exception as error:  # noqa: BLE001
        fail("manifest parses", str(error))
        return None


def declared_readings(manifest):
    out = set()
    for group in manifest.get("groups", []):
        for reading in group.get("readings", []):
            if isinstance(reading, str):
                out.add(reading.split(".", 1)[-1])
            elif isinstance(reading, dict) and reading.get("key"):
                out.add(str(reading["key"]).split(".", 1)[-1])
    return out


def check_manifest(manifest):
    if manifest is None:
        return
    ok("manifest parses", f"id={manifest.get('id')} version={manifest.get('version')}")

    version = manifest.get("version", "")
    readme = (ROOT / "README.md").read_text(encoding="utf-8")
    match = re.search(r"\*\*Version:\*\*\s*([0-9]+\.[0-9]+\.[0-9]+[^\s·]*)", readme)
    if not match:
        fail("README states a version", "no '**Version:** x.y.z' line in README.md")
    elif match.group(1) != version:
        fail("version matches the README", f"manifest {version} vs README {match.group(1)}")
    else:
        ok("version matches the README", version)

    changelog = ROOT / "CHANGELOG.md"
    if not changelog.is_file():
        fail("CHANGELOG.md exists", "version and changelog must move in the same commit")
    elif not re.search(rf"^##\s+\[?{re.escape(version)}\]?", changelog.read_text(encoding="utf-8"), re.M):
        fail("CHANGELOG documents the version", f"no '## {version}' heading")
    else:
        ok("CHANGELOG documents the version", version)

    for key in ("id", "entryClass", "minAndroidSdk", "capabilities"):
        if key not in manifest:
            fail("manifest declares " + key, "missing")
    entry = manifest.get("entryClass", "")
    entry_path = PLUGIN_SRC / Path(entry.replace(".", "/") + ".java")
    if entry and not entry_path.is_file():
        fail("entry class exists", f"{entry_path} not found")
    else:
        ok("entry class exists", entry)

    # readings published by the plugin must be declared, and vice versa
    text = java_text()
    published = literals(text, r'publishText\(\s*"([a-z0-9_]+)"')
    published |= literals(text, r'publishTextSensor\(\s*"([a-z0-9_]+)"')
    declared = declared_readings(manifest)
    missing = published - declared
    if missing:
        fail("every published reading is declared", f"undeclared: {sorted(missing)}")
    else:
        ok("every published reading is declared", f"{len(published)} readings")
    unused = declared - published
    if unused:
        fail("no reading is declared and never published", f"dead: {sorted(unused)}")
    else:
        ok("no reading is declared and never published")

    # settings the code drives through runAction must exist in the manifest
    settings = {s.get("key") for s in manifest.get("settings", []) if isinstance(s, dict)}
    unresolved = []
    action_keys = called_ids(text, "runActionSafe", settings, "runAction", unresolved)
    missing_actions = {key for key in action_keys if key not in settings}
    if missing_actions:
        # An action setting that does not exist logs "Unknown action setting" on the device and can
        # never be filled from the settings UI: the fix is the manifest, not the setting.
        fail("every runAction setting is declared", f"missing: {sorted(missing_actions)}")
    else:
        ok("every runAction setting is declared", f"{len(action_keys)} settings")

    # triggers the code fires must be declared (this is the 0.3.4 failure)
    triggers = {t.get("id") for t in manifest.get("triggers", []) if isinstance(t, dict)}
    fired = called_ids(text, "fireSafe", triggers, "fireSafe", unresolved)
    router = (PLUGIN_SRC / "me/jxl/kiosk/plugins/bleremote/KeyRouter.java").read_text(encoding="utf-8")
    named = router.split("public static String namedTrigger", 1)[-1].split("\n    }", 1)[0]
    fired |= {value for value in re.findall(r'return\s+"([A-Za-z0-9_]+)"', named) if value != "null"}
    missing_triggers = {trigger for trigger in fired if trigger not in triggers}
    if missing_triggers:
        # 0.3.4: an undeclared id made KS fail the session with "Unknown plugin trigger" before
        # SEARCH could start a turn. Never let one land again.
        fail("every fireTrigger id is declared", f"undeclared: {sorted(missing_triggers)}")
    else:
        ok("every fireTrigger id is declared", f"{len(fired)} triggers")
    if unresolved:
        fail("every dynamic id is understood by this check", f"unknown prefixes: {sorted(set(unresolved))}")

    commands = {c.get("id") for c in manifest.get("commands", []) if isinstance(c, dict)}
    # Only the ids in the plugin's own execute() dispatch: other methods take a "command" argument
    # too (the Hisense nav helper), and those are not plugin commands.
    execute_body = text.split("public synchronized void execute(", 1)[-1].split("\n    }", 1)[0]
    executed = literals(execute_body, r'"([A-Za-z0-9_]+)"\.equals\(command\)')
    if executed - commands:
        fail("every plugin command is declared", f"missing: {sorted(executed - commands)}")
    else:
        ok("every plugin command is declared", f"{len(executed)} commands")

    secrets = [s.get("key") for s in manifest.get("settings", [])
               if isinstance(s, dict) and s.get("type") == "secret"]
    bad = [key for key in secrets if s_default(manifest, key) != ""]
    if bad:
        fail("secret settings default to empty", f"non-empty defaults: {bad}")
    else:
        ok("secret settings default to empty", f"{len(secrets)} secrets")


def s_default(manifest, key):
    for setting in manifest.get("settings", []):
        if isinstance(setting, dict) and setting.get("key") == key:
            return setting.get("default", "")
    return ""


# ---- assets ------------------------------------------------------------------

def check_assets(manifest):
    assets = ROOT / "assets"
    if not assets.is_dir():
        ok("assets directory", "none")
        return
    files = sorted(path for path in assets.rglob("*") if path.is_file())
    total = sum(path.stat().st_size for path in files)
    if total > MAX_PACKAGE_BYTES:
        fail("asset budget", f"{total} bytes > {MAX_PACKAGE_BYTES}")
    else:
        ok("asset budget", f"{total} bytes in {len(files)} files")
    if len(files) + 3 > MAX_PACKAGE_FILES:
        fail("asset file count", f"{len(files)} files > {MAX_PACKAGE_FILES - 3}")
    else:
        ok("asset file count", str(len(files)))

    referenced = set()
    for path in java_sources():
        referenced |= literals(path.read_text(encoding="utf-8"), r'"([A-Za-z0-9_.-]+\.(?:wav|png|json|html|ttf))"')
    missing = {name for name in referenced if not (assets / name).is_file()}
    if missing:
        fail("referenced assets exist", f"missing: {sorted(missing)}")
    else:
        ok("referenced assets exist", f"{len(referenced)} referenced")

    version = (manifest or {}).get("version")
    package = ROOT / "dist" / f"{(manifest or {}).get('id')}-{version}.zip"
    if package.is_file():
        size = package.stat().st_size
        if size > MAX_PACKAGE_BYTES:
            fail("package size", f"{package.name} is {size} bytes > 4 MB")
        else:
            ok("package size", f"{package.name} {size} bytes")
        with zipfile.ZipFile(package) as archive:
            names = archive.namelist()
        if "kiosk-satellite-plugin.json" not in names:
            fail("package contains the manifest", str(names[:5]))
        else:
            ok("package contains the manifest", f"{len(names)} entries")
    else:
        print(f"  note  no built package for {version} yet (build.py writes it)")


# ---- secrets -----------------------------------------------------------------

SECRET_PATTERNS = [
    ("bearer token", re.compile(r"Bearer\s+[A-Za-z0-9._~+/=-]{20,}")),
    ("admin password assigned", re.compile(r"[A-Z0-9_]*_PASS\s*[:=]\s*[\"'][^\"'\s]{6,}")),
    ("home assistant token", re.compile(r"eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}")),
    ("webhook id literal", re.compile(r"[\"']webhook_id[\"']\s*:\s*[\"'][A-Za-z0-9_-]{16,}[\"']")),
    ("long base64 blob", re.compile(r"[A-Za-z0-9+/]{1024,}={0,2}")),
]

SKIP_DIRS = {"sdk", ".git", "dist", "artifacts", ".deps", "__pycache__", ".idea"}


def staged_files():
    """Everything a commit would carry: staged paths, or every tracked file with nothing staged."""
    import subprocess

    def run(args):
        return subprocess.run(args, cwd=ROOT, check=True, capture_output=True, text=True).stdout

    try:
        staged = [line for line in run(["git", "diff", "--cached", "--name-only"]).splitlines() if line]
        if staged:
            return [ROOT / name for name in staged], "staged"
    except Exception:  # noqa: BLE001 - no git, no staging: scan the tree
        pass
    return [
        path for path in ROOT.rglob("*")
        if path.is_file() and not (set(path.relative_to(ROOT).parts) & SKIP_DIRS)
    ], "working tree"


def check_secrets():
    files, scope = staged_files()
    hits = []
    for path in files:
        if not path.is_file():
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        for label, pattern in SECRET_PATTERNS:
            for match in pattern.finditer(text):
                hits.append(f"{path.relative_to(ROOT)}: {label}")
                break
    if hits:
        fail("secret scan", "; ".join(sorted(set(hits))))
    else:
        ok("secret scan", f"{len(files)} files ({scope})")


# This repository is public. A device address, a hostname or a home directory in it is a fact about
# somebody's house, not about the plugin — the admin host is a flag, and an example entity is
# sensor.example_tv_active_app. These two shapes are mechanical enough to gate; "no personal names or
# live entity ids" stays a review rule because a keyword list would only ever catch the last one.
LOCAL_PATTERNS = [
    ("private IPv4 address", re.compile(
        r"\b(?:10\.[0-9]{1,3}|192\.168|172\.(?:1[6-9]|2[0-9]|3[01]))\.[0-9]{1,3}\.[0-9]{1,3}\b")),
    ("home directory path", re.compile(
        r"(?:/home/[A-Za-z0-9._-]+/|/Users/[A-Za-z0-9._-]+/|[A-Za-z]:\\\\[Uu]sers\\\\[A-Za-z0-9._-]+)")),
]

UPSTREAM = ("tools/community_plugins.py", "tools/test_community_plugins.py", "tools/test_android_sdk.py",
            "tools/test_plugin_manifest.py", "tools/test_plugin_assets.py", "tools/android_sdk.py",
            "tools/plugin_assets.py", "tools/plugin_manifest.py")


def check_local_environment():
    files, scope = staged_files()
    hits = []
    for path in files:
        relative = path.relative_to(ROOT).as_posix()
        if relative in UPSTREAM or not path.is_file():
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        for label, pattern in LOCAL_PATTERNS:
            match = pattern.search(text)
            if match:
                line = text[:match.start()].count("\n") + 1
                hits.append(f"{relative}:{line}: {label}")
    if hits:
        fail("no local addresses or home paths", "; ".join(sorted(set(hits))))
    else:
        ok("no local addresses or home paths", f"{len(files)} files ({scope})")


def main():
    print("static checks")
    manifest = load_manifest()
    check_manifest(manifest)
    check_assets(manifest)
    check_secrets()
    check_local_environment()
    print()
    if failures:
        print(f"FAILED {len(failures)} of {checks} checks")
        for line in failures:
            print("  - " + line)
        return 1
    print(f"OK {checks} checks")
    return 0


if __name__ == "__main__":
    sys.exit(main())
