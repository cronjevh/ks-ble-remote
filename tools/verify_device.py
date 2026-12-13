#!/usr/bin/env python3
"""On-device verification through Kiosk Satellite's remote admin API.

**People are in the room.** `safe` is the default and stays silent: it reads, it asks the
turn-silence scripts to run their own guards with the set off, and it prints what it found.
`audible` makes the Show speak, click or stop the music, so it refuses to run without
`--confirm-audible`, prints exactly what will be heard and for how long first, and is a decision the
owner makes per run — never a step in a loop.

Order of evidence, cheapest and least intrusive first:

    readings -> plugin log lines -> entity/state reads -> audio dump -> by ear last

The admin address comes from `--host` or `KIOSK_ADMIN_URL`, and the password from `KIOSK_ADMIN_PASS`:
this repository is public, so neither an address nor a credential is baked into the code. The password
is never printed, never logged and never written to the snapshot file.

Subcommands
    preflight          reachable, installed version, running, error, restorable state -> snapshot
    install <zip>      installPlugin (trusted), then assert the new version is running
    readings           dump getPluginReadings as key=value (the cheap live probe)
    safe               silent checks: turn scripts with the set off, readings, volume/player snapshot
    restore <snap>     put every restorable value back and re-read to prove it
    audible            refuses without --confirm-audible; prints the plan, then plays the sounds
"""
import argparse
import base64
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PLUGIN_ID = "ble-tv-remote"
HOST_ENV = "KIOSK_ADMIN_URL"
PASSWORD_ENV = "KIOSK_ADMIN_PASS"
HA_URL_ENV = "HA_URL"
HA_TOKEN_ENV = "HA_TOKEN"
MAX_PACKAGE_BYTES = 4 * 1024 * 1024


class Failure(Exception):
    """A check that should stop the run and answer non-zero."""


class Kiosk:
    def __init__(self, host, timeout=15):
        if "@" in host:
            # A URL with userinfo would put a credential in the process list, the logs and any
            # paste of this output. The password belongs in KIOSK_ADMIN_PASS, nowhere else.
            raise Failure("the admin URL must not carry credentials; set KIOSK_ADMIN_PASS instead")
        self.host = host.rstrip("/")
        self.timeout = timeout
        self.token = None
        password = os.environ.get(PASSWORD_ENV)
        if not password:
            raise Failure(f"{PASSWORD_ENV} is not set in this environment")
        self._password = password

    def _request(self, method, path, body=None):
        data = None if body is None else json.dumps(body).encode("utf-8")
        request = urllib.request.Request(self.host + path, data=data, method=method)
        request.add_header("Content-Type", "application/json")
        if self.token:
            request.add_header("Authorization", "Bearer " + self.token)
        try:
            with urllib.request.urlopen(request, timeout=self.timeout) as response:
                raw = response.read()
        except urllib.error.HTTPError as error:
            detail = error.read().decode("utf-8", "replace")[:400]
            if error.code in (401, 403):
                raise Failure(f"{method} {path}: {error.code} (re-login and retry once) {detail}") from error
            raise Failure(f"{method} {path}: {error.code} {detail}") from error
        except urllib.error.URLError as error:
            raise Failure(f"{method} {path}: unreachable ({error.reason})") from error
        if not raw:
            return {}
        try:
            return json.loads(raw.decode("utf-8"))
        except ValueError:
            return {"raw": raw.decode("utf-8", "replace")}

    def login(self):
        # Tokens go stale quickly; log in at the top of every batch rather than reusing one.
        reply = self._request("POST", "/api/login", {"password": self._password})
        token = reply.get("token") or reply.get("accessToken") or reply.get("access_token")
        if not token:
            raise Failure(f"/api/login answered without a token: {sorted(reply)}")
        self.token = token
        return self

    def command(self, name, body=None, retry=True):
        """Run one admin command and return its `data`, which is what every caller wants."""
        try:
            reply = self._request("POST", "/api/commands/" + name, body if body is not None else {})
        except Failure as error:
            if retry and "401" in str(error):
                self.login()
                reply = self._request("POST", "/api/commands/" + name, body if body is not None else {})
            else:
                raise
        # The admin API answers {"ok": true, "data": ...}: unwrap so callers see the payload, and
        # turn a refusal into a failure instead of a dict a caller might mistake for success.
        if isinstance(reply, dict) and "ok" in reply:
            if not reply.get("ok"):
                raise Failure(f"{name}: {reply.get('error') or reply}")
            return reply.get("data")
        return reply

    def settings(self):
        reply = self._request("GET", "/api/settings")
        out = {}
        for item in reply.get("settings", []):
            if isinstance(item, dict) and "key" in item:
                out[item["key"]] = item.get("value")
        return out

    def patch_settings(self, values):
        # PATCH takes a bare map of setting -> value; {"values": ...} is rejected with no hint.
        return self._request("PATCH", "/api/settings", values)

    def logs(self, limit=500):
        return self._request("GET", f"/api/logs?limit={limit}").get("logs", [])


# ---- readings ----------------------------------------------------------------

def plugin_readings(kiosk):
    reply = kiosk.command("getPluginReadings", {"id": PLUGIN_ID})
    readings = reply.get("readings", []) if isinstance(reply, dict) else (reply or [])
    out = {}
    for item in readings:
        if isinstance(item, dict) and "key" in item:
            out[item["key"]] = item.get("state")
    return out


def installed_plugin(kiosk):
    reply = kiosk.command("listPlugins", {})
    plugins = reply.get("plugins", []) if isinstance(reply, dict) else (reply or [])
    for plugin in plugins:
        if isinstance(plugin, dict) and plugin.get("id") == PLUGIN_ID:
            return plugin
    return None


def entity_of(reading):
    """`binary_sensor.x = on` -> `binary_sensor.x`."""
    if not reading or "=" not in reading:
        return None
    name = reading.split("=", 1)[0].strip()
    return name or None


def state_of_entity(kiosk, entity_id):
    """The entity's live state through the admin API's own HA read (`getHaEntityState` is a plugin
    host command and 400s here)."""
    if not entity_id:
        return None
    try:
        reply = kiosk.command("haPluginReadEntity", {"entityId": entity_id})
    except Failure:
        return None
    if not isinstance(reply, dict):
        return None
    if reply.get("status") == "available":
        return str(reply.get("state"))
    return str(reply.get("status"))


# ---- preflight ---------------------------------------------------------------

# Matched as prefixes, so a renamed or suffixed host key (audio.media_volume_pct) is still caught.
RESTORABLE_PREFIXES = ("audio.media_volume", "audio.master_volume", "audio.mic_gain_db")


def capture_state(kiosk):
    settings = kiosk.settings()
    restorable = {
        key: value for key, value in settings.items()
        if any(key.startswith(prefix) for prefix in RESTORABLE_PREFIXES)
    }
    readings = plugin_readings(kiosk)
    tv_entity = entity_of(readings.get("tv_power"))
    silence_entity = entity_of(readings.get("silence"))
    snapshot = {
        "taken_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "host": kiosk.host,
        "settings": restorable,
        "tv_power_entity": tv_entity,
        "tv_power": state_of_entity(kiosk, tv_entity),
        "silence_entity": silence_entity,
        "silence": state_of_entity(kiosk, silence_entity),
        "music": readings.get("music"),
        "ks_volume": readings.get("ks_volume"),
    }
    return snapshot


def write_snapshot(snapshot, path):
    path = Path(path).resolve()
    artifacts = (ROOT / "artifacts").resolve()
    if ROOT.resolve() in path.parents and artifacts not in path.parents:
        # The snapshot records the device address; writing it a tracked path is how a local detail
        # ends up committed. artifacts/ is gitignored, so only it is allowed.
        raise Failure(f"refusing to write a snapshot to {path}: use the gitignored artifacts/ directory")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(snapshot, indent=2) + "\n", encoding="utf-8")
    return path


def default_snapshot_path():
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    return ROOT / "artifacts" / f"device-snapshot-{stamp}.json"


def cmd_preflight(kiosk, args):
    kiosk.login()
    plugin = installed_plugin(kiosk)
    if not plugin:
        raise Failure(f"{PLUGIN_ID} is not installed")
    print(f"device          {kiosk.host}")
    print(f"installed       {plugin.get('version')}  running={plugin.get('running')}  error={plugin.get('error')!r}")
    snapshot = capture_state(kiosk)
    path = write_snapshot(snapshot, args.snapshot or default_snapshot_path())
    print(f"snapshot        {path}")
    for key, value in snapshot["settings"].items():
        print(f"  {key:28} {value}")
    print(f"  tv              {snapshot['tv_power_entity']} = {snapshot['tv_power']}")
    print(f"  silence switch  {snapshot['silence_entity']} = {snapshot['silence']}")
    if not plugin.get("running"):
        raise Failure("the plugin is installed but not running")
    return 0


# ---- install -----------------------------------------------------------------

def cmd_install(kiosk, args):
    package = Path(args.zip)
    if not package.is_file():
        raise Failure(f"{package} does not exist (build it first: make build)")
    if package.stat().st_size > MAX_PACKAGE_BYTES:
        raise Failure(f"{package.name} is over the 4 MB install cap")
    kiosk.login()
    before = installed_plugin(kiosk)
    target = package_version(package)
    encoded = base64.b64encode(package.read_bytes()).decode("ascii")
    print(f"installing      {package.name} ({package.stat().st_size} bytes)")
    print("note            an install restarts Kiosk Satellite: the wake word and any playback stop")
    kiosk.command("installPlugin", {"data": encoded, "trusted": True}, retry=False)
    deadline = time.time() + 60
    plugin = None
    while time.time() < deadline:
        plugin = installed_plugin(kiosk)
        if plugin and plugin.get("running") and plugin.get("error") in (None, ""):
            break
        time.sleep(2)
    if not plugin:
        raise Failure("the plugin disappeared after the install")
    print(f"installed       {before.get('version') if before else '?'} -> {plugin.get('version')}")
    print(f"state           running={plugin.get('running')} error={plugin.get('error')!r}")
    if not plugin.get("running") or plugin.get("error") not in (None, ""):
        raise Failure("the new version is not running cleanly")
    if target and plugin.get("version") != target:
        # An install the device ignored leaves the old build running, and every later reading would
        # be attributed to code that was never deployed.
        raise Failure(f"the device still reports {plugin.get('version')}, not the packaged {target}")
    print(f"proven          the device reports the packaged version {target}")
    return 0


# ---- readings ----------------------------------------------------------------

def package_version(package):
    """The version inside the zip's manifest, which is what the device must report afterwards."""
    import zipfile

    with zipfile.ZipFile(package) as archive:
        manifest = json.loads(archive.read("kiosk-satellite-plugin.json").decode("utf-8"))
    return manifest.get("version")


def cmd_readings(kiosk, args):
    kiosk.login()
    readings = plugin_readings(kiosk)
    if not readings:
        raise Failure("no readings published — is the plugin enabled?")
    width = max(len(key) for key in readings)
    for key in sorted(readings):
        print(f"{key.ljust(width)}  {readings[key]}")
    return 0


# ---- safe --------------------------------------------------------------------

def ha_service(domain, service, entity_id):
    """Call one Home Assistant service, when this host has an HA token. True when accepted."""
    ha_url = os.environ.get(HA_URL_ENV)
    token = os.environ.get(HA_TOKEN_ENV)
    if not ha_url or not token:
        return False
    body = json.dumps({"entity_id": entity_id}).encode("utf-8")
    request = urllib.request.Request(
        f"{ha_url.rstrip('/')}/api/services/{domain}/{service}", data=body, method="POST")
    request.add_header("Authorization", "Bearer " + token)
    request.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return 200 <= response.status < 300
    except Exception:  # noqa: BLE001 - reported by the caller as "not restored"
        return False


def turn_script_last_triggered(service):
    """HA-side proof that a script actually ran, when this host has an HA token."""
    ha_url = os.environ.get(HA_URL_ENV)
    token = os.environ.get(HA_TOKEN_ENV)
    if not ha_url or not token:
        return None
    entity = "script." + service
    request = urllib.request.Request(f"{ha_url.rstrip('/')}/api/states/{entity}")
    request.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            state = json.loads(response.read().decode("utf-8"))
        return state.get("last_triggered")
    except Exception:  # noqa: BLE001 - an absent HA token is reported, not guessed
        return None


def cmd_safe(kiosk, args):
    kiosk.login()
    plugin = installed_plugin(kiosk)
    if not plugin:
        raise Failure(f"{PLUGIN_ID} is not installed")
    ok = True
    print(f"installed       {plugin.get('version')}  running={plugin.get('running')}  error={plugin.get('error')!r}")
    if not plugin.get("running") or plugin.get("error") not in (None, ""):
        ok = False
        print("FAIL            the plugin is not running cleanly")

    readings = plugin_readings(kiosk)
    tv = readings.get("tv_power", "")
    print(f"tv power        {tv}")
    print(f"turn mute       {readings.get('turn_gate')}")
    print(f"music           {readings.get('music')}")
    print(f"kiosk volume    {readings.get('ks_volume')}")

    if "= on" in tv:
        print("skipped         turn-mute exercise: the set is on, and the scripts' own guards are the")
        print("                only safe path while someone may be watching. Re-run with the TV off.")
    else:
        # With the set off the script logs "skipped: the set is off" and only its last_triggered
        # moves — silent, idempotent, and it proves the call path end to end.
        before = turn_script_last_triggered("ks_tv_turn_mute")
        kiosk.command("runPluginCommand", {"id": PLUGIN_ID, "command": "testTurnMute"})
        time.sleep(2)
        after = turn_script_last_triggered("ks_tv_turn_mute")
        gate = plugin_readings(kiosk).get("turn_gate", "")
        print(f"turn mute       {gate}")
        if gate.startswith("failed"):
            ok = False
            print("FAIL            testTurnMute did not reach a script or a webhook")
        if before is not None and after is not None and before == after:
            ok = False
            print("FAIL            script.ks_tv_turn_mute.last_triggered did not move")
        if before is None:
            print("unproven        last_triggered: no HA_URL/HA_TOKEN in this environment, so the")
            print("                script's own record could not be read (the reading above is the plugin's)")

        kiosk.command("runPluginCommand", {"id": PLUGIN_ID, "command": "testTurnUnmute"})
        time.sleep(2)
        print(f"turn unmute     {plugin_readings(kiosk).get('turn_gate')}")

    for command in ("getVolume", "sendspinStatus"):
        try:
            reply = kiosk.command(command, {"channel": "master"} if command == "getVolume" else {})
            print(f"{command:15} {json.dumps(reply, sort_keys=True)[:200]}")
        except Failure as error:
            print(f"{command:15} unavailable: {error}")

    for entry in kiosk.logs(200):
        message = str(entry.get("message", ""))
        if "plugin:ble-tv-remote" == entry.get("tag") or "key sounds" in message or "music:" in message:
            print(f"log {entry.get('time')} {entry.get('tag')} {message}")
    return 0 if ok else 1


# ---- restore -----------------------------------------------------------------

def cmd_restore(kiosk, args):
    snapshot = json.loads(Path(args.snapshot).read_text(encoding="utf-8"))
    saved = snapshot.get("settings", {})
    if not saved:
        # "proven 0 settings match" would be a proof of nothing: refuse rather than report success.
        raise Failure("the snapshot holds no restorable settings — nothing could be proven restored")
    kiosk.login()
    current = kiosk.settings()
    patch = {key: value for key, value in saved.items() if key in current and current[key] != value}
    unknown = sorted(set(saved) - set(current))
    if patch:
        kiosk.patch_settings(patch)
        print(f"restored        {', '.join(sorted(patch))}")
    else:
        print("restored        nothing to change; the values already match the snapshot")
    if unknown:
        print(f"not restorable  {', '.join(unknown)} (the device has no such setting now)")
    time.sleep(1)
    current = kiosk.settings()
    wrong = {key: current.get(key) for key, value in saved.items()
             if key in current and current.get(key) != value}
    if wrong:
        raise Failure(f"values did not come back: {wrong}")
    print(f"proven          {len(saved) - len(unknown)} settings match the snapshot")

    # The silence switch is not a KS setting: restore it through Home Assistant, or say plainly that
    # it was not restored (ADR 0003 lists it, so silence here would be a false proof).
    switch = snapshot.get("silence_entity")
    wanted = snapshot.get("silence")
    if switch and wanted:
        live = state_of_entity(kiosk, switch)
        if live == wanted:
            print(f"switch          {switch} already {wanted}")
        elif ha_service("input_boolean", "turn_on" if wanted == "on" else "turn_off", switch):
            time.sleep(1)
            live = state_of_entity(kiosk, switch)
            if live != wanted:
                raise Failure(f"{switch} did not return to {wanted} (now {live})")
            print(f"restored        {switch} = {wanted}")
        else:
            raise Failure(
                f"{switch} is {live}, the snapshot wants {wanted}, and no HA_URL/HA_TOKEN is set "
                "to restore it")
    return 0


# ---- audible -----------------------------------------------------------------

AUDIBLE_PLAN = [
    ("testClick", "one short tick (~120 ms)"),
    ("testReject", "one low double thud (~300 ms)"),
    ("testThinkingCue", "one soft two-tone fall (~400 ms)"),
]


def cmd_audible(kiosk, args):
    if not args.confirm_audible:
        print("audible tests are opt-in per run. These are the sounds that would play:")
        for command, description in AUDIBLE_PLAN:
            print(f"  {command:16} {description}")
        print("\nnothing was played. Re-run with --confirm-audible when the room agrees.")
        return 2
    kiosk.login()
    readings = plugin_readings(kiosk)
    if "= on" in readings.get("tv_power", ""):
        print("warning         the TV is on; these sounds play on the Show's own speaker, not the set")
    print("plan:")
    for command, description in AUDIBLE_PLAN:
        print(f"  {command:16} {description}")
    print("playing now — ask the room to listen once, then stop")
    for command, _ in AUDIBLE_PLAN:
        kiosk.command("runPluginCommand", {"id": PLUGIN_ID, "command": command})
        time.sleep(1.5)
    print("done            grade it by ear: accepted, refused and working must sound different")
    return 0


# ---- main --------------------------------------------------------------------

def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument(
        "--host",
        default=os.environ.get(HOST_ENV),
        help=f"admin API base URL, such as http://<show-ip>:2324 (or {HOST_ENV})",
    )
    parser.add_argument("--snapshot", help="snapshot path (preflight writes it, restore reads it)")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("preflight", help="reachable, version, running, restorable state -> snapshot")
    install = sub.add_parser("install", help="install a built zip and assert it is running")
    install.add_argument("zip")
    sub.add_parser("readings", help="dump the plugin's readings")
    sub.add_parser("safe", help="silent checks only (the default posture)")
    restore = sub.add_parser("restore", help="put the snapshot's values back and prove it")
    restore.add_argument("snapshot")
    audible = sub.add_parser("audible", help="the sounds — refuses without --confirm-audible")
    audible.add_argument("--confirm-audible", action="store_true")

    args = parser.parse_args(argv)
    if not args.host:
        parser.error(f"no device address: pass --host or set {HOST_ENV}")
    try:
        kiosk = Kiosk(args.host)
        handler = {
            "preflight": cmd_preflight,
            "install": cmd_install,
            "readings": cmd_readings,
            "safe": cmd_safe,
            "restore": cmd_restore,
            "audible": cmd_audible,
        }[args.command]
        return handler(kiosk, args)
    except Failure as error:
        print(f"FAILED: {error}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
