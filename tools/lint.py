#!/usr/bin/env python3
"""Static analysis gates: javac's own warnings, Python syntax, and shellcheck when it exists.

The plugin's sources are compiled with ``-Xlint:all -Werror``, so a warning is a build failure: a
raw-type Map, an unchecked cast or a dead local in this one class is a decision nobody reviewed.
The upstream SDK is compiled separately without ``-Werror`` — its deprecation notes are not ours to
fix, and they must not mask a warning in our own code.

Optional linters (ruff, flake8, shellcheck) run when installed and are reported, never silently
skipped and never installed by this script.
"""
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PLUGIN_SRC = ROOT / "src"
SDK_SRC = ROOT / "sdk" / "src"


def java_tool(name):
    java_home = os.environ.get("JAVA_HOME")
    return str(Path(java_home) / "bin" / name) if java_home else name


def platform_jar():
    sdk_root = Path(
        os.environ.get("ANDROID_HOME", os.environ.get("ANDROID_SDK_ROOT", str(Path.home() / "android-sdk")))
    )
    requested = os.environ.get("ANDROID_PLATFORM")
    if requested:
        jar = sdk_root / "platforms" / f"android-{requested}" / "android.jar"
        if not jar.is_file():
            raise SystemExit(f"Install Android platform android-{requested} (ANDROID_PLATFORM) before linting.")
        return jar
    try:
        platforms = sdk_root / "platforms"
        candidates = sorted(
            (int(jar.parent.name.split("-")[1].split(".")[0]), jar)
            for jar in platforms.glob("android-*/android.jar")
            if jar.parent.name.split("-")[1].split(".")[0].isdigit()
        )
    except Exception:  # noqa: BLE001
        candidates = []
    if not candidates:
        raise SystemExit("Install a numbered Android SDK platform (ANDROID_HOME) before linting.")
    return candidates[-1][1]


def run(label, command, **kwargs):
    print(f"$ {' '.join(str(part) for part in command)}")
    result = subprocess.run(command, **kwargs)
    if result.returncode != 0:
        print(f"{label}: FAILED")
        return False
    print(f"{label}: ok")
    return True


def main():
    platform = str(platform_jar())
    failures = []

    with tempfile.TemporaryDirectory(prefix="kiosk-plugin-lint-") as temp:
        temp = Path(temp)
        sdk_classes = temp / "sdk"
        sdk_classes.mkdir()
        plugin_classes = temp / "plugin"
        plugin_classes.mkdir()

        if not run(
            "javac sdk (warnings allowed)",
            [java_tool("javac"), "--release", "8", "-Xlint:all", "-cp", platform,
             "-d", str(sdk_classes), *map(str, sorted(SDK_SRC.rglob("*.java")))],
        ):
            failures.append("sdk")

        if not run(
            "javac plugin (-Xlint:all -Werror)",
            # -Xlint:-options: JDK 21 warns that -source/-target 8 is obsolete. That is our
            # toolchain choice for Android, not a defect in the sources, and -Werror would turn it
            # into a failure on CI while a JDK 17 machine passes. Everything else stays fatal.
            [java_tool("javac"), "--release", "8", "-Xlint:all", "-Xlint:-options", "-Werror",
             "-cp", os.pathsep.join([str(sdk_classes), platform]),
             "-d", str(plugin_classes), *map(str, sorted(PLUGIN_SRC.rglob("*.java")))],
        ):
            failures.append("plugin warnings")

    if not run("python compileall tools", [sys.executable, "-m", "compileall", "-q", str(ROOT / "tools")]):
        failures.append("python")

    ruff = shutil.which("ruff")
    if ruff:
        if not run("ruff check tools", [ruff, "check", str(ROOT / "tools")]):
            failures.append("ruff")
    else:
        print("ruff: not installed (skipped, not failed)")

    flake8 = shutil.which("flake8")
    if flake8:
        if not run("flake8 tools", [flake8, "--max-line-length=120", str(ROOT / "tools")]):
            failures.append("flake8")
    else:
        print("flake8: not installed (skipped, not failed)")

    shellcheck = shutil.which("shellcheck")
    shell_scripts = sorted(ROOT.rglob("*.sh"))
    if shell_scripts and shellcheck:
        if not run("shellcheck", [shellcheck, *map(str, shell_scripts)]):
            failures.append("shellcheck")
    elif shell_scripts:
        print("shellcheck: not installed but .sh files exist (skipped, not failed)")
    else:
        print("shellcheck: no shell scripts")

    if failures:
        print(f"\nlint: FAILED ({', '.join(failures)})")
        return 1
    print("\nlint: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
