#!/usr/bin/env python3
"""Compile the SDK, this plugin and its own tests, then run them.

Every test here is ours, under ``tests/``, and runs on JUnit 5. The upstream SDK ships demo plugins
(``HelloWorldTest`` and friends) that this repository does not have, so the old run of them is gone:
it failed with a missing class no matter what changed.

Exit status is non-zero on a compile error or a failing test. The JUnit console jar is pinned by
version *and* sha256 into the gitignored ``tools/.deps/`` and downloaded only when it is missing or
does not match — a checksum mismatch is a hard failure, never a silent upgrade.
"""
import hashlib
import os
import subprocess
import time
import sys
import tempfile
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_sdk import android_platform  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
JUNIT_VERSION = "1.10.2"
JUNIT_SHA256 = "a1de557821293ce903c213c694165fff532cf92081bac4238b9e05b35f04f43f"
# Two mirrors: repo1 rate-limits shared CI addresses (HTTP 429), and the artifact is identical at
# both. Whichever answers must still match the pinned sha256, so a mirror cannot substitute a jar.
JUNIT_URLS = [
    (
        "https://repo1.maven.org/maven2/org/junit/platform/"
        f"junit-platform-console-standalone/{JUNIT_VERSION}/"
        f"junit-platform-console-standalone-{JUNIT_VERSION}.jar"
    ),
    (
        # Google's mirror of Maven Central: a different host and quota from repo1.
        "https://maven-central.storage-download.googleapis.com/maven2/org/junit/platform/"
        f"junit-platform-console-standalone/{JUNIT_VERSION}/"
        f"junit-platform-console-standalone-{JUNIT_VERSION}.jar"
    ),
    (
        "https://repo.maven.apache.org/maven2/org/junit/platform/"
        f"junit-platform-console-standalone/{JUNIT_VERSION}/"
        f"junit-platform-console-standalone-{JUNIT_VERSION}.jar"
    ),
]
DEPS = ROOT / "tools" / ".deps"
JUNIT_JAR = DEPS / f"junit-platform-console-standalone-{JUNIT_VERSION}.jar"
TEST_PACKAGE = "me.jxl.kiosk.plugins.bleremote"


def digest(path):
    sha = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            sha.update(block)
    return sha.hexdigest()


def junit_jar():
    """The pinned test runner, downloaded once and verified every run."""
    if JUNIT_JAR.is_file() and digest(JUNIT_JAR) == JUNIT_SHA256:
        return JUNIT_JAR
    DEPS.mkdir(parents=True, exist_ok=True)
    print(f"downloading junit-platform-console-standalone {JUNIT_VERSION} -> {JUNIT_JAR}")
    partial = JUNIT_JAR.with_suffix(".part")
    last_error = None
    # Three mirrors, two rounds each with a backoff: a 429 from repo1 is a rate limit on the shared
    # runner address, not a missing artifact, and the first round often hits it.
    attempts = [(url, round_number) for round_number in range(2) for url in JUNIT_URLS]
    delay = 5
    for url, round_number in attempts:
        try:
            urllib.request.urlretrieve(url, partial)
            last_error = None
            break
        except Exception as error:  # noqa: BLE001 - try the next mirror
            last_error = error
            partial.unlink(missing_ok=True)
            if round_number == 0 and url == JUNIT_URLS[-1]:
                time.sleep(delay)
                delay *= 3
    if last_error is not None:
        raise SystemExit(
            f"could not download the JUnit console jar: {last_error}\n"
            f"place it at {JUNIT_JAR} (sha256 {JUNIT_SHA256}) to run the tests offline."
        ) from last_error
    found = digest(partial)
    if found != JUNIT_SHA256:
        partial.unlink(missing_ok=True)
        raise SystemExit(f"junit jar sha256 mismatch: expected {JUNIT_SHA256}, got {found}")
    partial.replace(JUNIT_JAR)
    return JUNIT_JAR


def java_tool(name):
    java_home = os.environ.get("JAVA_HOME")
    return str(Path(java_home) / "bin" / name) if java_home else name


def main():
    root = ROOT
    sdk_root = Path(
        os.environ.get(
            "ANDROID_HOME", os.environ.get("ANDROID_SDK_ROOT", str(Path.home() / "Android" / "Sdk"))
        )
    )
    requested = os.environ.get("ANDROID_PLATFORM")
    try:
        platform = str(android_platform(sdk_root, requested))
    except ValueError as error:
        raise SystemExit(str(error)) from error

    jar = junit_jar()
    sources = [
        *sorted((root / "sdk/src").rglob("*.java")),
        *sorted((root / "src").rglob("*.java")),
        *sorted((root / "tests").rglob("*.java")),
    ]
    if not any((root / "tests").rglob("*.java")):
        raise SystemExit("no tests found under tests/ — a gate that runs nothing is not a gate")

    # The SDK's overlay classes use Android views. The tests never draw one, so the platform's
    # stub classes are enough to compile and load them (and KeyClick finds no audio path at
    # runtime, which is the documented behaviour when Android's own APIs are unreachable).
    with tempfile.TemporaryDirectory(prefix="kiosk-plugin-test-") as directory:
        subprocess.run(
            [
                java_tool("javac"),
                "--release",
                "8",
                "-Xlint:all",
                "-cp",
                os.pathsep.join([str(jar), platform]),
                "-d",
                directory,
                *map(str, sources),
            ],
            check=True,
        )
        subprocess.run(
            [
                java_tool("java"),
                "-jar",
                str(jar),
                "execute",
                "--class-path",
                os.pathsep.join([directory, platform]),
                "--select-package",
                TEST_PACKAGE,
                "--details=tree",
                "--disable-banner",
                "--fail-if-no-tests",
            ],
            check=True,
            cwd=root,
        )

    for script in (
        "test_android_sdk.py",
        "test_plugin_manifest.py",
        "test_plugin_assets.py",
        "test_community_plugins.py",
        # The gates themselves: each case injects a defect and asserts check.py fails on it.
        "test_gates.py",
    ):
        subprocess.run([sys.executable, str(root / "tools" / script)], check=True)

    print("\ntests: OK")


if __name__ == "__main__":
    main()
