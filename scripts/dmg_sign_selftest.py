#!/usr/bin/env python3
"""Offline self-test of `scripts/dmg_sign.py`: the payload rule and the pinned team, on synthetic bundles, on any host
(ADR 0164 decision 4). `checks.yml`'s `guards` job runs it; `app-release.yml`'s `check` runs it before it decides.

    python3 scripts/dmg_sign_selftest.py
"""
from __future__ import annotations

import json
import os
import pathlib
import shutil
import struct
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import dmg_sign as ds  # noqa: E402

failures: list[str] = []


def refused(what: str, call, says: str) -> None:
    try:
        got = call()
    except ds.Refused as e:
        if says not in str(e):
            failures.append(f"{what}: refused with {str(e)!r}, which does not say {says!r}")
        return
    failures.append(f"{what}: not refused, gave {got!r}")


def macho(code: bytes, signature: bytes | None) -> bytes:
    """A thin 64-bit Mach-O: a `__LINKEDIT` segment and, when signed, a code signature that ends the file."""
    ncmds, sizeofcmds = (2, 72 + 16) if signature is not None else (1, 72)
    head = struct.pack("<IiiIIIII", ds.MH_MAGIC_64, 0x0100000C, 0, 2, ncmds, sizeofcmds, 0, 0)
    body_at = 32 + sizeofcmds
    end = body_at + len(code)
    size = len(code) + (len(signature) if signature is not None else 0)
    seg = struct.pack("<II16sQQQQiiII", ds.LC_SEGMENT_64, 72, b"__LINKEDIT", 0x100000000, (size + 0x3FFF) & ~0x3FFF,
                      body_at, size, 1, 1, 0, 0)
    cmds = seg + (struct.pack("<IIII", ds.LC_CODE_SIGNATURE, 16, end, len(signature)) if signature is not None else b"")
    return head + cmds + code + (signature or b"")


def bundle(root: pathlib.Path, binary: bytes, framework: bytes, signed: bool) -> pathlib.Path:
    app = root / ds.APP
    (app / "Contents" / "MacOS").mkdir(parents=True)
    (app / "Contents" / "Info.plist").write_bytes(b"<plist/>")
    (app / "Contents" / "Resources").mkdir()
    (app / "Contents" / "Resources" / "Assets.car").write_bytes(b"assets")
    (app / "Contents" / "MacOS" / "veyq").write_bytes(binary)
    os.chmod(app / "Contents" / "MacOS" / "veyq", 0o755)
    fw = app / "Contents" / "Frameworks" / "VeyqCore.framework"
    (fw / "Versions" / "A").mkdir(parents=True)
    (fw / "Versions" / "A" / "VeyqCore").write_bytes(framework)
    (fw / "Versions" / "Current").symlink_to("A")
    (fw / "VeyqCore").symlink_to("Versions/Current/VeyqCore")
    if signed:
        (app / "Contents" / "_CodeSignature").mkdir()
        (app / "Contents" / "_CodeSignature" / "CodeResources").write_bytes(b"seal")
        (fw / "Versions" / "A" / "_CodeSignature").mkdir()
        (fw / "Versions" / "A" / "_CodeSignature" / "CodeResources").write_bytes(b"seal")
    return app


CODE, CORE = b"\x90" * 64, b"\x91" * 96
LINKER, RELEASE = b"\xfa\xde\x0c\xc0" + b"a" * 12, b"\xfa\xde\x0c\xc0" + b"developer id" * 9

with tempfile.TemporaryDirectory() as tmp:
    t = pathlib.Path(tmp)

    def pair(name: str, signed_binary: bytes | None = None, signed_core: bytes | None = None):
        staged = bundle(t / name / "staged", macho(CODE, LINKER), macho(CORE, LINKER), signed=False)
        made = bundle(t / name / "signed", signed_binary or macho(CODE, RELEASE), signed_core or macho(CORE, RELEASE), True)
        return staged, made

    staged, made = pair("ok")
    try:
        if ds.compare(staged, made) != 2:
            failures.append("a signed pair: not two executables counted")
    except ds.Refused as e:
        failures.append(f"a signed pair refused: {e}")
    (made / ds.PROFILE).write_bytes(b"profile")
    try:
        ds.compare(staged, made)
    except ds.Refused as e:
        failures.append(f"a provisioning profile refused: {e}")

    staged, made = pair("code", signed_binary=macho(b"\x90" * 63 + b"\xcc", RELEASE))
    refused("an executable changed beyond its signature", lambda: ds.compare(staged, made), "beyond its signature")

    staged, made = pair("res")
    (made / "Contents" / "Resources" / "Assets.car").write_bytes(b"assetz")
    refused("a resource changed", lambda: ds.compare(staged, made), "no executable")

    staged, made = pair("extra")
    (made / "Contents" / "Resources" / "extra.txt").write_bytes(b"x")
    refused("a file added", lambda: ds.compare(staged, made), "no signature")

    staged, made = pair("gone")
    (made / "Contents" / "Resources" / "Assets.car").unlink()
    refused("a file removed", lambda: ds.compare(staged, made), "removed")

    staged, made = pair("mode")
    os.chmod(made / "Contents" / "MacOS" / "veyq", 0o775)
    refused("a mode changed", lambda: ds.compare(staged, made), "mode")

    staged, made = pair("link")
    (made / "Contents" / "Frameworks" / "VeyqCore.framework" / "Versions" / "Current").unlink()
    (made / "Contents" / "Frameworks" / "VeyqCore.framework" / "Versions" / "Current").symlink_to("B")
    refused("a link moved", lambda: ds.compare(staged, made), "points elsewhere")

    staged, made = pair("presigned")
    (staged / "Contents" / "_CodeSignature").mkdir()
    refused("a staged app that is signed", lambda: ds.compare(staged, made), "signed already")

    fat = struct.pack(">II", 0xCAFEBABE, 1) + b"\0" * 64
    staged = bundle(t / "fat" / "staged", fat, macho(CORE, LINKER), signed=False)
    made = bundle(t / "fat" / "signed", fat, macho(CORE, RELEASE), signed=True)
    refused("a universal binary", lambda: ds.compare(staged, made), "universal")

    torn = bytearray(macho(CODE, RELEASE))
    struct.pack_into("<I", torn, 32 + 72 + 12, len(RELEASE) - 1)  # datasize one short: the signature no longer ends it
    refused("a signature that does not end the file", lambda: ds.unsigned_image(bytes(torn), "torn"), "does not end")

    # the team: empty is the state until the owner's account exists, and refuses
    for value, says in (("", "names no Apple team"), ("abc", "no Apple Team ID")):
        pin = t / f"signer-{len(value)}.json"
        pin.write_text(json.dumps({"team": value}), encoding="utf-8")
        refused(f"the team `{value}`", lambda: ds.team(pin), says)
    pin = t / "signer-ok.json"
    pin.write_text(json.dumps({"team": "ABCDE12345"}), encoding="utf-8")
    if ds.team(pin) != "ABCDE12345":
        failures.append("a Team ID was not read")

if failures:
    print("DMG SIGN SELF-TEST FAILED:")
    for f in failures:
        print("  -", f)
    sys.exit(1)
print("dmg sign self-test OK")
