#!/usr/bin/env python3
"""The Android app's release APK (ADR 0164 decisions 3 and 4): built unsigned, a copy signed with a throwaway key and
checked, and that copy smoke-started on an emulator. Checks' `apk` job runs `all --smoke`; the unsigned APK is what a
release stages and `app-release.yml` signs with the project's own key (`scripts/apk_sign.py sign`).

    python3 src/mobile/android/package.py build              # :android:assembleRelease → build/android/package/veyq-<version>.apk
    python3 src/mobile/android/package.py sign-copy          # → build/android/package/signed/, a throwaway key's
    python3 src/mobile/android/package.py smoke [--emulator | --avd <name>]  # the signed copy started to its sign-in
    python3 src/mobile/android/package.py all [--smoke]      # the three in order

**build** runs Gradle's release variant, whose versionName and versionCode are the Android family's (`app_family.py
version` and `build-number`, read by the build itself) and whose *About veyq* names that version; it refuses an APK
whose `versionName` is not the family's count, or that is signed (AGP signs no release variant without a signing
config, and this build has none: the release key never meets Gradle).

**sign-copy** is `apk_sign.sign(…, throwaway=True)`: the pinned apksigner and zipalign, v2 and v3 alone, `apksigner
verify`, `zipalign -c` and the entry-for-entry comparison with the staged APK — every check the release's signature
passes, but under a key made for the one call. Its bytes are never staged.

**smoke** needs a device `adb` sees (ANDROID_SERIAL picks one of several), or `--emulator` to start one: Android
`SMOKE_API`'s Google APIs image for the host's architecture installed with sdkmanager and an AVD `veyq-smoke` made for
it — or, with `--avd <name>`, an AVD that exists —, the emulator started headless on a port of its own, read-only (what
it writes is thrown away, so a developer's AVD keeps its apps), and waited for until it has booted.
It installs the signed copy, checks the installed versionCode is the APK's, starts the launcher activity, waits until
the screen (`uiautomator dump`) shows the sign-in's Secret Key field (words.json's `signin_secret_key`) with no crash in
the log, and uninstalls it; the emulator it started is stopped. Each wait has a budget and says what it saw.
"""
from __future__ import annotations

import argparse
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "scripts"))
import apk_sign  # noqa: E402 - the one signing path, the release's and this copy's
import app_family  # noqa: E402 - the family's version, the one count
import repo_layout  # noqa: E402

PACKAGE = repo_layout.MOBILE / "build" / "android" / "package"
UNSIGNED = repo_layout.MOBILE_ANDROID / "build" / "outputs" / "apk" / "release" / "android-release-unsigned.apk"
APP_ID = "app.veyq"
# The smoke's system image: Android 16, the newest one with Google's APIs for both architectures a runner or a Mac has.
# The app's minimum is Android 12 (31); Android 17 stops the app reaching a home network's server (inbox #1441), which a
# smoke to the sign-in does not reach.
SMOKE_API = "36"
AVD = "veyq-smoke"
BOOT_BUDGET_S = 600
SIGN_IN_BUDGET_S = 180


def sdk() -> Path:
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not home:
        sys.exit("package: no ANDROID_HOME — the Android SDK builds and checks the APK")
    return Path(home)


def run(*args: str, cwd: Path | None = None, capture: bool = False, check: bool = True) -> str:
    done = subprocess.run(args, cwd=cwd, check=False, text=True, capture_output=capture)
    if check and done.returncode != 0:
        said = (done.stderr or done.stdout or "").strip()[-800:] if capture else ""
        sys.exit(f"package: `{' '.join(args[:3])} …` exited {done.returncode}{': ' + said if said else ''}")
    return done.stdout if capture else ""


def apk_name() -> str:
    return app_family.packages("android", ROOT)["apk"][0]


def staged() -> Path:
    return PACKAGE / apk_name()


def signed() -> Path:
    return PACKAGE / "signed" / apk_name()


def badging(apk: Path) -> dict[str, str]:
    """The manifest's package line, as aapt2 reads it from the APK."""
    out = run(str(sdk() / "build-tools" / apk_sign.BUILD_TOOLS / "aapt2"), "dump", "badging", str(apk), capture=True)
    return dict(re.findall(r"(\w+)='([^']*)'", out.splitlines()[0]))


def build() -> int:
    version = app_family.version("android", ROOT)
    try:
        apk_sign.install_tools()  # the aapt2 below and the signing's apksigner and zipalign
    except apk_sign.Refused as e:
        sys.exit(f"package: {e}")
    shutil.rmtree(PACKAGE, ignore_errors=True)
    UNSIGNED.unlink(missing_ok=True)
    run("./gradlew", "--no-daemon", ":android:assembleRelease", cwd=repo_layout.MOBILE)
    if not UNSIGNED.is_file():
        sys.exit(f"package: Gradle left no {UNSIGNED.relative_to(ROOT)} — a release signing config would have signed it")
    try:
        apk_sign.unsigned(UNSIGNED)
    except apk_sign.Refused as e:
        sys.exit(f"package: {e}")
    got = badging(UNSIGNED)
    want = {"name": APP_ID, "versionName": version, "versionCode": str(app_family.build_number(version))}
    if {k: got.get(k) for k in want} != want:
        sys.exit(f"package: the APK says {got}, not {want}")
    PACKAGE.mkdir(parents=True)
    shutil.copy2(UNSIGNED, staged())
    print(f"package: {staged().relative_to(ROOT)} ({staged().stat().st_size:,} bytes), {APP_ID} {version} "
          f"(versionCode {want['versionCode']}), unsigned")
    return 0


def sign_copy() -> int:
    if not staged().is_file():
        sys.exit(f"package: no {staged().relative_to(ROOT)}: run `package.py build` first")
    shutil.rmtree(signed().parent, ignore_errors=True)
    try:
        apk_sign.sign(staged(), signed().parent, throwaway=True)
    except apk_sign.Refused as e:
        sys.exit(f"package: {e}")
    return 0


# ---- the smoke ------------------------------------------------------------------------------------------------------

SMOKE_PORT = "5584"  # the emulator's console port, its serial `emulator-5584`: no other emulator on the host is addressed


def adb(*args: str, check: bool = True) -> str:
    return run(str(sdk() / "platform-tools" / "adb"), *args, capture=True, check=check)


def abi() -> str:
    return "arm64-v8a" if platform.machine().lower() in ("arm64", "aarch64") else "x86_64"


def start_emulator(avd: str | None) -> subprocess.Popen:
    if avd is None:
        image = f"system-images;android-{SMOKE_API};google_apis;{abi()}"
        manager = sdk() / "cmdline-tools" / "latest" / "bin"
        started = time.monotonic()
        run(str(manager / "sdkmanager"), "--install", "emulator", "platform-tools", image, capture=True)
        run(str(manager / "avdmanager"), "create", "avd", "--force", "--name", AVD, "--package", image, "--device",
            "medium_phone", capture=True)
        print(f"package: {image} installed and {AVD} made in {time.monotonic() - started:.0f} s")
    os.environ["ANDROID_SERIAL"] = f"emulator-{SMOKE_PORT}"
    emulator = subprocess.Popen(
        [str(sdk() / "emulator" / "emulator"), "-avd", avd or AVD, "-port", SMOKE_PORT, "-read-only", "-no-window",
         "-no-audio", "-no-boot-anim", "-no-snapshot", "-no-metrics", "-gpu", "swiftshader_indirect",
         "-camera-back", "none", "-camera-front", "none"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    booting = time.monotonic()
    adb("wait-for-device")
    while adb("shell", "getprop", "sys.boot_completed", check=False).strip() != "1":
        if emulator.poll() is not None:
            sys.exit(f"package: the emulator exited {emulator.returncode} while booting")
        if time.monotonic() - booting > BOOT_BUDGET_S:
            emulator.kill()
            sys.exit(f"package: the emulator did not boot within {BOOT_BUDGET_S} s")
        time.sleep(5)
    print(f"package: the emulator booted in {time.monotonic() - booting:.0f} s")
    return emulator


def sign_in_words() -> str:
    words = json.loads((repo_layout.MOBILE / "words" / "words.json").read_text(encoding="utf-8"))
    return words["signin_secret_key"]["en"]


def smoke(emulator: bool, avd: str | None = None) -> int:
    apk = signed()
    if not apk.is_file():
        sys.exit(f"package: no {apk.relative_to(ROOT)}: run `package.py sign-copy` first")
    device = start_emulator(avd) if emulator or avd else None
    try:
        want = badging(apk)["versionCode"]
        adb("uninstall", APP_ID, check=False)
        adb("logcat", "-b", "all", "-c")
        adb("install", str(apk))
        installed = re.search(r"versionCode=(\d+)", adb("shell", "dumpsys", "package", APP_ID))
        if not installed or installed.group(1) != want:
            sys.exit(f"package: the installed {APP_ID} has versionCode {installed and installed.group(1)}, not {want}")
        activity = adb("shell", "cmd", "package", "resolve-activity", "--brief", "-c",
                       "android.intent.category.LAUNCHER", APP_ID).strip().splitlines()[-1]
        started = time.monotonic()
        adb("shell", "am", "start", "-W", "-n", activity)
        field, seen = sign_in_words(), ""
        while True:
            crash = adb("logcat", "-b", "crash", "-d")
            if APP_ID in crash:
                sys.exit(f"package: {APP_ID} crashed:\n{crash.strip()[-1500:]}")
            adb("shell", "uiautomator", "dump", "/sdcard/veyq-smoke.xml", check=False)
            seen = adb("exec-out", "cat", "/sdcard/veyq-smoke.xml", check=False)
            if f'text="{field}"' in seen and APP_ID in seen:
                break
            if time.monotonic() - started > SIGN_IN_BUDGET_S:
                texts = sorted(set(re.findall(r' text="([^"]+)"', seen)))[:20]
                sys.exit(f"package: no sign-in on screen within {SIGN_IN_BUDGET_S} s; the screen says {texts}")
            time.sleep(3)
        print(f"package: {activity} showed its sign-in ({field!r}) {time.monotonic() - started:.0f} s after its start, "
              f"versionCode {want}")
        adb("uninstall", APP_ID)
    finally:
        if device is not None:
            adb("emu", "kill", check=False)
            try:
                device.wait(timeout=60)
            except subprocess.TimeoutExpired:
                device.kill()
    return 0


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    verbs = parser.add_subparsers(dest="verb", required=True)
    verbs.add_parser("build", help="the unsigned release APK, at the family's version")
    verbs.add_parser("sign-copy", help="a copy signed with a throwaway key, verified and compared")
    s = verbs.add_parser("smoke", help="the signed copy installed and started to its sign-in")
    s.add_argument("--emulator", action="store_true", help="start an emulator for it, and stop it after")
    s.add_argument("--avd", help="start this AVD (read-only) instead of making veyq-smoke")
    a = verbs.add_parser("all", help="build, sign-copy and, with --smoke, smoke on an emulator it starts")
    a.add_argument("--smoke", action="store_true")
    args = parser.parse_args()
    if args.verb == "build":
        sys.exit(build())
    if args.verb == "sign-copy":
        sys.exit(sign_copy())
    if args.verb == "smoke":
        sys.exit(smoke(args.emulator, args.avd))
    sys.exit(build() or sign_copy() or (smoke(True) if args.smoke else 0))


if __name__ == "__main__":
    main()
