#!/usr/bin/env python3
"""Offline self-test of `scripts/dmg_sign.py`: the payload rule and the pinned team, on synthetic bundles, on any host
(ADR 0164 decision 4). `checks.yml`'s `guards` job runs it; `app-release.yml`'s `check` runs it before it decides.

    python3 scripts/dmg_sign_selftest.py
"""
from __future__ import annotations

import datetime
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

    # notarization: what stapling adds is allowed only after it, and only Apple's acceptance passes
    staged, made = pair("stapled")
    (made / ds.TICKET).write_bytes(b"ticket")
    refused("a ticket before the notarization", lambda: ds.compare(staged, made), "signing added")
    if ds.compare(staged, made, frozenset({ds.PROFILE, ds.TICKET})) != 2:
        failures.append("the stapled app is refused")
    for name in ("KEY_P8", "KEY_ID", "ISSUER_ID"):
        os.environ.pop(f"VEYQ_NOTARY_{name}", None)
    refused("no notary key", lambda: ds.Notary(t), "no notary key")
    os.environ.update(VEYQ_NOTARY_KEY_P8="key", VEYQ_NOTARY_KEY_ID="ID", VEYQ_NOTARY_ISSUER_ID="issuer")
    notary = ds.Notary(t)
    if (t / "notary.p8").stat().st_mode & 0o077:
        failures.append("the notary key's file is readable by others")
    for answer, says in (('{"id": "1", "status": "Invalid"}', "Invalid\nApple's log"), ('{"id": "1", "status": "In Progress"}', "In Progress"),
                         ("Error: HTTP status code: 401", "no answer\nError: HTTP status code: 401")):
        notary._ask = lambda verb, *a, answer=answer: answer if verb == "submit" else "Apple's log"
        refused(f"the answer {answer}", lambda: notary.accept(t / "veyq.zip"), says)
    notary._ask = lambda *a: '{"id": "1", "status": "Accepted"}'
    notary.accept(t / "veyq.zip")

    # the Mac's profile and the entitlements a release adds
    asked = ds.team_entitlements("ABCDE12345")
    if asked != {"com.apple.security.device.camera": True, "com.apple.application-identifier": "ABCDE12345.app.veyq",
                 "com.apple.developer.team-identifier": "ABCDE12345", "keychain-access-groups": ["ABCDE12345.app.veyq.shared"]}:
        failures.append(f"a release is signed with {asked}")
    now = datetime.datetime(2027, 1, 1)
    good = {"Name": "veyq", "TeamIdentifier": ["ABCDE12345"], "ProvisionsAllDevices": True, "DeveloperCertificates": [b"cert"],
            "ExpirationDate": datetime.datetime(2028, 1, 1), "Entitlements": {
                "com.apple.application-identifier": "ABCDE12345.app.veyq", "com.apple.developer.team-identifier": "ABCDE12345",
                "keychain-access-groups": ["ABCDE12345.*"]}}

    def hold(**changed) -> str:
        ds.hold_profile({**good, **changed}, ds.BUNDLE_ID, "ABCDE12345", b"cert", asked, ds.DEVELOPER_ID, now)
        return "held"

    if hold() != "held":
        failures.append("the good Developer ID profile is refused")
    refused("a store's profile on the Mac", lambda: hold(ProvisionsAllDevices=False), "is no Developer ID profile")
    refused("a development profile", lambda: hold(ProvisionedDevices=["a Mac"]), "is no Developer ID profile")
    refused("another app's profile", lambda: hold(Entitlements={**good["Entitlements"], "com.apple.application-identifier": "ABCDE12345.me.other"}), "is made for")
    refused("a profile without the Keychain", lambda: hold(Entitlements={k: v for k, v in good["Entitlements"].items() if k != "keychain-access-groups"}), "does not grant keychain-access-groups")
    refused("a profile for another certificate", lambda: hold(DeveloperCertificates=[b"other"]), "does not name the certificate")

    # the team: empty refuses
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
