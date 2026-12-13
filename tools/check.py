#!/usr/bin/env python3
"""Static gates: the manifest against the code, the asset budget, and what a commit would publish.

These are the checks that would have caught 0.3.4 — a plugin that fired a trigger its manifest did
not declare, which made Kiosk Satellite fail the whole session ("Unknown plugin trigger") before the
voice key could start a turn. The manifest is the contract the host validates, so a mismatch between
it and the Java is a build error here, not a discovery on a live device.

A check that cannot understand a call site **fails** rather than skipping it. Reporting PASS over a
shape the parser does not recognise is how a gate becomes decoration: the first version of this file
matched only lowercase string literals, so a reading published as `turnGate` or through a variable
was invisible while the gate printed "14 readings".
"""
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "kiosk-satellite-plugin.json"
PLUGIN_SRC = ROOT / "src"
PACKAGE = "me/jxl/kiosk/plugins/bleremote"
MAX_PACKAGE_BYTES = 4 * 1024 * 1024
MAX_PACKAGE_FILES = 512

# Which capitalised directions the code can build for a given prefix. Keyed by the literal prefix,
# because "tvVolume" + Up is a thing and "tvVolume" + Left is not; an unknown prefix is a failure
# rather than a guess, so a new dynamic id cannot slip past the cross-check.
DIRECTION_SETS = {
    "tvVolume": ("Up", "Down"),
    "tvDpad": ("Up", "Down", "Left", "Right"),
    "dpad": ("Up", "Down", "Left", "Right"),
}

# Kiosk Satellite's own cap (android/.../plugins/PluginManifest.kt: MAX_SETTINGS = 50). Exceed it
# and installPlugin answers 400 "Too many settings" before the plugin is even staged.
HOST_CAP_SETTINGS = 50

SETTING_TYPES = {"boolean", "text", "string", "entity", "secret", "action", "number", "select", "list"}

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


def method_body(text, signature):
    """The body of the first method whose signature matches, by counting braces."""
    match = re.search(signature, text)
    if not match:
        return ""
    start = text.find("{", match.end())
    if start < 0:
        return ""
    depth = 0
    for index in range(start, len(text)):
        char = text[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return text[start + 1:index]
    return ""


def call_ids(text, name, unresolved, where):
    """
    The ids passed to `name(...)`: literals, and the dynamic forms this check understands expanded
    to every id they can build. A call site in any other shape is recorded as unresolved, and an
    unresolved call site is a failure — the gate cannot prove that id is declared.
    """
    ids = set()
    declaration = re.compile(rf"\b(?:void|boolean|String|int|RouteDecision)\s+{name}\s*\(")
    for match in re.finditer(rf"\b{name}\s*\(", text):
        line_start = text.rfind("\n", 0, match.start()) + 1
        line = text[line_start:text.find("\n", match.start())]
        if declaration.search(line):
            continue  # the method's own signature
        rest = text[match.end():]
        literal = re.match(r'\s*"([A-Za-z0-9_]+)"\s*[,)]', rest)
        if literal:
            ids.add(literal.group(1))
            continue
        prefixed = re.match(
            r'\s*"([A-Za-z0-9_]+)"\s*\+\s*KeyRouter\.capitalize\([^)]*\)'
            r'(?:\s*\+\s*"([A-Za-z0-9_]*)"\s*)?\)', rest)
        if prefixed:
            prefix, suffix = prefixed.group(1), prefixed.group(2) or ""
            directions = DIRECTION_SETS.get(prefix)
            if directions is None:
                unresolved.append(f"{where}: {name} with unknown prefix {prefix!r}")
                continue
            ids |= {prefix + direction + suffix for direction in directions}
            continue
        if name == "fireSafe" and re.match(r"\s*named\s*\)", rest):
            continue  # resolved through KeyRouter.namedTrigger's return values, below
        unresolved.append(f"{where}: {name} call is not a shape this check understands")
    return ids


# ---- manifest ----------------------------------------------------------------

def load_manifest():
    try:
        return json.loads(MANIFEST.read_text(encoding="utf-8"))
    except Exception as error:  # noqa: BLE001
        fail("manifest parses", str(error))
        return None


def declared_readings(manifest):
    out = []
    for group in manifest.get("groups", []):
        for reading in group.get("readings", []):
            if isinstance(reading, str):
                out.append(reading.split(".", 1)[-1])
            elif isinstance(reading, dict) and reading.get("key"):
                out.append(str(reading["key"]).split(".", 1)[-1])
    return out


def duplicates(values):
    seen, dupes = set(), set()
    for value in values:
        if value in seen:
            dupes.add(value)
        seen.add(value)
    return sorted(dupes)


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

    settings_list = [s for s in manifest.get("settings", []) if isinstance(s, dict)]
    settings = {s.get("key") for s in settings_list}
    triggers_list = [t for t in manifest.get("triggers", []) if isinstance(t, dict)]
    triggers = {t.get("id") for t in triggers_list}
    commands_list = [c for c in manifest.get("commands", []) if isinstance(c, dict)]
    commands = {c.get("id") for c in commands_list}

    for label, values in (
        ("setting", [s.get("key") for s in settings_list]),
        ("trigger", [t.get("id") for t in triggers_list]),
        ("command", [c.get("id") for c in commands_list]),
        ("reading", declared_readings(manifest)),
    ):
        dupes = duplicates(values)
        if dupes:
            fail(f"no duplicate {label}s", str(dupes))
        else:
            ok(f"no duplicate {label}s", str(len(values)))

    # PluginManifest.kt rejects the whole install past these counts ("Too many settings") — a
    # manifest that passes here and fails there wastes a device restart per attempt. Buttons and
    # display groups are counted the same way when they are declared.
    caps = {
        "settings": (len(settings_list), HOST_CAP_SETTINGS),
        "commands": (len(commands_list), 20),
        "triggers": (len(triggers_list), 20),
        "buttons": (len(manifest.get("buttons") or []), 20),
        "display groups": (len(manifest.get("groups") or []), 20),
    }
    over = [f"{name} {count} > {cap}" for name, (count, cap) in caps.items() if count > cap]
    if over:
        fail("the manifest fits the host's limits", "; ".join(over))
    else:
        ok("the manifest fits the host's limits",
           f"settings {caps['settings'][0]}/{HOST_CAP_SETTINGS}")

    types = {str(s.get("type")) for s in settings_list}
    bad_types = sorted(types - SETTING_TYPES)
    if bad_types:
        fail("every setting type is one the host knows", str(bad_types))
    else:
        ok("every setting type is one the host knows", f"{len(types)} types")

    text = java_text()
    unresolved = []

    published = call_ids(text, "publishText", unresolved, "readings")
    plugin_file = (PLUGIN_SRC / PACKAGE / "BleTvRemotePlugin.java").read_text(encoding="utf-8")
    forwarder = method_body(plugin_file, r"void\s+publishText\s*\(\s*String")
    for match in re.finditer(r"host\.publishTextSensor\s*\(", plugin_file):
        rest = plugin_file[match.end():]
        literal = re.match(r'\s*"([A-Za-z0-9_]+)"\s*[,)]', rest)
        in_forwarder = match.start() > plugin_file.find(forwarder) if forwarder else False
        if literal:
            published.add(literal.group(1))
        elif not in_forwarder:
            unresolved.append("readings: a host publishTextSensor call outside the forwarding helper")
    declared = set(declared_readings(manifest))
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

    read = set(re.findall(r'settings\.get\(\s*"([A-Za-z0-9_.]+)"\s*\)', text))
    unknown_settings = read - settings
    if unknown_settings:
        fail("every setting the code reads is declared", f"unknown: {sorted(unknown_settings)}")
    else:
        ok("every setting the code reads is declared", f"{len(read)} keys")

    action_keys = call_ids(text, "runActionSafe", unresolved, "runAction")
    missing_actions = action_keys - settings
    if missing_actions:
        # An action setting that does not exist logs "Unknown action setting" on the device and can
        # never be filled from the settings UI: the fix is the manifest, not the setting.
        fail("every runAction setting is declared", f"missing: {sorted(missing_actions)}")
    else:
        ok("every runAction setting is declared", f"{len(action_keys)} settings")

    fired = call_ids(text, "fireSafe", unresolved, "fireSafe")
    router = (PLUGIN_SRC / PACKAGE / "KeyRouter.java").read_text(encoding="utf-8")
    named = method_body(router, r"String\s+namedTrigger\s*\(")
    fired |= {value for value in re.findall(r'return\s+"([A-Za-z0-9_]+)"', named) if value != "null"}
    missing_triggers = fired - triggers
    if missing_triggers:
        # 0.3.4: an undeclared id made KS fail the session with "Unknown plugin trigger" before
        # SEARCH could start a turn. Never let one land again.
        fail("every fireTrigger id is declared", f"undeclared: {sorted(missing_triggers)}")
    else:
        ok("every fireTrigger id is declared", f"{len(fired)} triggers")

    plugin = (PLUGIN_SRC / PACKAGE / "BleTvRemotePlugin.java").read_text(encoding="utf-8")
    execute_body = method_body(plugin, r"\bexecute\s*\(\s*String\s+command")
    if not execute_body:
        fail("the plugin command dispatch was found", "execute(String, Map) body not located")
    else:
        # Both orders a Java author writes without thinking: "x".equals(command) and command.equals("x").
        # Reading only the first let a seventh, undeclared command sit in the dispatch and pass.
        executed = set(re.findall(r'"([A-Za-z0-9_]+)"\s*\.equals\(\s*command\s*\)', execute_body))
        executed |= set(re.findall(r'command\s*\.equals\(\s*"([A-Za-z0-9_]+)"\s*\)', execute_body))
        if not executed:
            fail("every plugin command is declared", "dispatch found, no command ids in it")
        elif executed - commands:
            fail("every plugin command is declared", f"missing: {sorted(executed - commands)}")
        else:
            ok("every plugin command is declared", f"{len(executed)} commands")

    enum = method_body(
        (PLUGIN_SRC / PACKAGE / "RouteDecision.java").read_text(encoding="utf-8"),
        r"enum\s+Channel")
    channels = {name.strip() for name in re.findall(r"\b([A-Z][A-Z0-9_]+)\b", enum)}
    apply_body = method_body(plugin, r"void\s+apply\s*\(\s*RouteDecision")
    handled = set(re.findall(r"case\s+([A-Z][A-Z0-9_]*)\s*:", apply_body))
    unhandled = channels - handled
    if unhandled:
        fail("every route channel has an effect", f"no case in apply(): {sorted(unhandled)}")
    else:
        ok("every route channel has an effect", f"{len(channels)} channels")

    if unresolved:
        fail("every call site is a shape this check understands", "; ".join(sorted(set(unresolved))))
    else:
        ok("every call site is a shape this check understands")

    secrets = [s.get("key") for s in settings_list if s.get("type") == "secret"]
    bad = [key for key in secrets if setting_default(settings_list, key) != ""]
    if bad:
        fail("secret settings default to empty", f"non-empty defaults: {bad}")
    else:
        ok("secret settings default to empty", f"{len(secrets)} secrets")


def setting_default(settings, key):
    for setting in settings:
        if setting.get("key") == key:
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
        referenced |= set(re.findall(
            r'"([A-Za-z0-9_.-]+\.(?:wav|png|json|html|ttf))"', path.read_text(encoding="utf-8")))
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


# ---- secrets and local details ------------------------------------------------

SECRET_PATTERNS = [
    ("bearer token", re.compile(r"Bearer\s+[A-Za-z0-9._~+/=-]{20,}")),
    ("admin password assigned", re.compile(r"[A-Z0-9_]*_PASS\s*[:=]\s*[\"\'][^\"\'\s]{6,}")),
    ("home assistant token", re.compile(r"eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}")),
    ("webhook id literal", re.compile(r"[\"\']webhook_id[\"\']\s*:\s*[\"\'][A-Za-z0-9_-]{16,}[\"\']")),
    ("url with credentials", re.compile(r"://[^\s/\"\'`@]+:[^\s/\"\'`@]+@")),
    ("long base64 blob", re.compile(r"[A-Za-z0-9+/]{1024,}={0,2}")),
]

# This repository is public. A device address, a hostname or a home directory in it is a fact about
# somebody's house, not about the plugin. These shapes are mechanical enough to gate; personal names
# and live entity ids stay a review rule, because a keyword list would only catch the last one.
# The device's own `exportConfig` dump: what a Kiosk Satellite config file actually looks like. The
# generic patterns missed every field of it (the hostname has no .lan suffix, the password is not an
# env assignment, the keys are short), so `artifacts/` being gitignored was the only thing between
# this public repository and a dump. These match the field names, and require a value long enough to
# be a real secret rather than a placeholder or an empty string.
CONFIG_DUMP_PATTERNS = [
    # The dump names its fields in dotted form ("device.hostname", "remote.password"), so the key is
    # matched by its last segment: requiring the whole literal missed the two shapes the review named.
    ("device hostname", re.compile(
        r'"(?:[A-Za-z0-9_]+\.)?(?:hostname|deviceName)"\s*:\s*"[A-Za-z0-9-]{6,}"')),
    ("config secret field", re.compile(
        r'"(?:[A-Za-z0-9_]+\.)?(?:password|adminPassword|intercomKey|intercom\.key|btProxyKey|'
        r'btproxy\.key|apiKey|api_key|secret|psk)"\s*:\s*"[^"\s]{8,}"')),
    # A bare "device.something" id cannot be matched without hitting real plugin keys like
    # "device.volume", so the dump is recognised by the fields that only a dump carries.
]

LOCAL_PATTERNS = [
    ("private IPv4 address", re.compile(
        r"\b(?:10\.[0-9]{1,3}|192\.168|172\.(?:1[6-9]|2[0-9]|3[01]))\.[0-9]{1,3}\.[0-9]{1,3}\b")),
    ("home directory path", re.compile(
        r"(?:/home/[A-Za-z0-9._-]+/|/Users/[A-Za-z0-9._-]+/|[A-Za-z]:[\\/][Uu]sers[\\/][A-Za-z0-9._-]+)")),
    ("private hostname", re.compile(r"\b[a-z0-9][a-z0-9-]*\.(?:lan|local|internal|home)\b")),
]

SKIP_DIRS = {"sdk", ".git", "dist", "artifacts", ".deps", "__pycache__", ".idea"}


def staged_files():
    """Every file a commit could carry: the whole tree, plus anything staged that is outside it.

    Scanning only the staged paths was a hole: `make check` is the gate you run before pushing, which
    is exactly when files are staged, and an unstaged secret in README.md then went through with
    "secret scan — 1 files". The tree walk is cheap; there is no reason to narrow it.
    """

    files = [
        path for path in ROOT.rglob("*")
        if path.is_file() and not (set(path.relative_to(ROOT).parts) & SKIP_DIRS)
    ]
    try:
        staged = subprocess.run(
            ["git", "diff", "--cached", "--name-only", "--diff-filter=ACMR"],
            cwd=ROOT, check=True, capture_output=True, text=True).stdout.split("\n")
    except Exception:  # noqa: BLE001 - no git: the tree walk is all there is
        return files, "working tree"
    known = {path.resolve() for path in files}
    extra = [ROOT / name for name in staged if name and (ROOT / name).resolve() not in known]
    return files + [path for path in extra if path.is_file()], "working tree + staged"


def scan(files, patterns, label):
    hits = []
    for path in files:
        if not path.is_file():
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        for name, pattern in patterns:
            match = pattern.search(text)
            if match:
                line = text[:match.start()].count("\n") + 1
                hits.append(f"{path.relative_to(ROOT)}:{line}: {name}")
    if hits:
        fail(label, "; ".join(sorted(set(hits))))
    else:
        ok(label, f"{len(files)} files")


def check_history():
    """
    The tree can be clean while the history is not — and a pushed branch is public forever. Scan
    every diff the repository carries, not just its tip.
    """
    try:
        log = subprocess.run(
            ["git", "log", "-p", "--all", "--format=commit %H", "--", "."],
            cwd=ROOT, capture_output=True, text=True, timeout=180,
        ).stdout
    except Exception as error:  # noqa: BLE001 - no git: nothing to scan
        print(f"  note  history not scanned ({error})")
        return
    # Messages too: a credential pasted into a commit body is in the history for good, and the diff
    # scan cannot see it because no file contains it.
    try:
        messages = subprocess.run(
            ["git", "log", "--all", "--format=%H%n%B%n---"], cwd=ROOT,
            capture_output=True, text=True, check=True, timeout=180).stdout
    except Exception:  # noqa: BLE001 - the diff scan above already ran
        messages = ""
    message_hits = []
    for block in messages.split("---"):
        commit = block.strip().split("\n", 1)[0][:12]
        for name, pattern in SECRET_PATTERNS + CONFIG_DUMP_PATTERNS + LOCAL_PATTERNS:
            if pattern.search(block):
                message_hits.append(f"{commit} (message): {name}")
                break

    current = ""
    hits = list(message_hits)
    for line in log.splitlines():
        if line.startswith("commit "):
            current = line.split()[1][:12]
            continue
        if line.startswith(("+++", "---", "@@", "-")):
            continue  # removals: the parent commit that added the line is scanned on its own
        # Both classes: the scan used to apply only the local-detail patterns while docs/testing.md
        # promised secrets were checked "in the tree or in history". A committed-then-reverted token
        # passed. The history is the copy that cannot be edited away, so it is scanned hardest.
        for name, pattern in SECRET_PATTERNS + CONFIG_DUMP_PATTERNS + LOCAL_PATTERNS:
            if pattern.search(line):
                hits.append(f"{current}: {name}")
                break
    if hits:
        fail("history carries no secrets or local details", "; ".join(sorted(set(hits))[:5]))
    else:
        ok("history carries no secrets or local details", "every commit scanned")


def main():
    print("static checks")
    manifest = load_manifest()
    check_manifest(manifest)
    check_assets(manifest)
    files, scope = staged_files()
    scan(files, SECRET_PATTERNS + CONFIG_DUMP_PATTERNS, "secret scan")
    scan(files, LOCAL_PATTERNS, "no local addresses, hostnames or home paths")
    check_history()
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
