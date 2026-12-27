#!/usr/bin/env python3
"""Offline self-test of `scripts/ipa_sign.py`: the entitlements, the profile's refusals and the payload rule with its two
profiles, on any host. `checks.yml`'s `guards` job and `testflight.yml`'s `check` job run it."""
from __future__ import annotations

import copy
import datetime
import hashlib
import json
import pathlib
import struct
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import dmg_sign as ds  # noqa: E402
import ipa_sign as ipa  # noqa: E402

TEAM, CERT, NOW = "ABCDE12345", b"the certificate", datetime.datetime(2027, 1, 1)
failures: list[str] = []


def refused(what: str, call, says: str) -> None:
    try:
        failures.append(f"{what}: not refused, gave {call()!r}")
    except ds.Refused as e:
        if says not in str(e):
            failures.append(f"{what}: refused with {str(e)!r}, which does not say {says!r}")


# the committed entitlements, filled in
asked = {i: ipa.entitlements(i, path.read_bytes(), TEAM) for i, path, _ in ipa.BUNDLES.values()}
for bundle_id, got in asked.items():
    if got["application-identifier"] != f"{TEAM}.{bundle_id}" or got["get-task-allow"] is not False \
            or got["keychain-access-groups"] != [f"{TEAM}.app.veyq.shared"] \
            or got["com.apple.security.application-groups"] != ["group.app.veyq"]:
        failures.append(f"{bundle_id}'s entitlements are {got}")
refused("a build setting left in", lambda: ipa.entitlements("app.veyq", b"<plist><dict><key>a</key><string>$(X)</string></dict></plist>", TEAM), "nobody filled in")

# the profile
granted = {**asked["app.veyq"], "keychain-access-groups": [f"{TEAM}.*", "com.apple.token"]}
good = {"Name": "veyq", "TeamIdentifier": [TEAM], "Entitlements": granted, "ExpirationDate": datetime.datetime(2027, 6, 1),
        "DeveloperCertificates": [b"an older one", CERT]}


def hold(**changed) -> str:
    profile = copy.deepcopy(good)
    profile["Entitlements"].update(changed.pop("entitlements", {}))
    for key in changed.pop("without", ()):
        del profile["Entitlements"][key]
    profile.update(changed)
    ipa.hold_profile(profile, "app.veyq", TEAM, hashlib.sha1(CERT).hexdigest().upper(), asked["app.veyq"], NOW)
    return "held"


if hold() != "held":
    failures.append("the good profile is refused")
refused("another team's profile", lambda: hold(TeamIdentifier=["ZZZZZ99999"]), "is of team")
refused("the extension's profile", lambda: hold(entitlements={"application-identifier": f"{TEAM}.app.veyq.share"}), "is made for")
refused("a wildcard profile", lambda: hold(entitlements={"application-identifier": f"{TEAM}.*"}), "is made for")
refused("an ad hoc profile", lambda: hold(ProvisionedDevices=["a phone"]), "no App Store profile")
refused("an enterprise profile", lambda: hold(ProvisionsAllDevices=True), "no App Store profile")
refused("a development profile", lambda: hold(entitlements={"get-task-allow": True}), "no App Store profile")
refused("an expired profile", lambda: hold(ExpirationDate=NOW), "expired")
refused("a profile for another certificate", lambda: hold(DeveloperCertificates=[b"another"]), "does not name the certificate")
refused("a profile without the app group", lambda: hold(without=["com.apple.security.application-groups"]), "does not grant com.apple.security.application-groups")
refused("a profile for another keychain group", lambda: hold(entitlements={"keychain-access-groups": ["OTHER.*"]}), "does not grant keychain-access-groups")
refused("a profile without TestFlight", lambda: hold(without=["beta-reports-active"]), "does not grant beta-reports-active")

# the payload rule: the two profiles may be added, and no third
with tempfile.TemporaryDirectory() as tmp:
    staged, signed = pathlib.Path(tmp) / "staged", pathlib.Path(tmp) / "signed"
    binary = struct.pack("<IiiIIIII", ds.MH_MAGIC_64, 0x0100000C, 0, 2, 0, 0, 0, 0) + b"code"
    for app in (staged, signed):
        (app / "PlugIns" / "VeyqShare.appex").mkdir(parents=True)
        (app / "veyq").write_bytes(binary)
    for rel in ipa.PROFILES:
        (signed / rel).write_bytes(b"profile")
    if ipa.PROFILES != {"embedded.mobileprovision", "PlugIns/VeyqShare.appex/embedded.mobileprovision"}:
        failures.append(f"the profiles go to {ipa.PROFILES}")
    if ds.compare(staged, signed, ipa.PROFILES) != 1:
        failures.append("the two profiles are refused")
    refused("a profile the Mac's rule does not know", lambda: ds.compare(staged, signed), "signing added")
    (signed / "PlugIns" / ipa.PROFILE).write_bytes(b"profile")
    refused("a third profile", lambda: ds.compare(staged, signed, ipa.PROFILES), "signing added")

    # An iPhone executable has no signature before: signing adds the last load command and fills up to 16 bytes.
    def macho(code: bytes, signature: bytes = b"", fill: bytes = b"\0" * 8) -> bytes:
        body = code + (fill if signature else b"")
        seg = struct.pack("<II16sQQQQiiII", ds.LC_SEGMENT_64, 72, b"__LINKEDIT", 0, len(body + signature), 0, len(body + signature), 1, 1, 0, 0)
        cmds = seg + (struct.pack("<IIII", ds.LC_CODE_SIGNATURE, 16, 128 + len(body), len(signature)) if signature else b"")
        head = struct.pack("<IiiIIIII", ds.MH_MAGIC_64, 0x0100000C, 0, 2, 2 if signature else 1, len(cmds), 0, 0)
        return (head + cmds).ljust(128, b"\0") + body + signature

    (signed / "PlugIns" / ipa.PROFILE).unlink()
    (staged / "veyq").write_bytes(macho(b"c" * 24))
    (signed / "veyq").write_bytes(macho(b"c" * 24, b"signature"))
    if ds.compare(staged, signed, ipa.PROFILES) != 1:
        failures.append("an executable signed for the first time is refused")
    for what, forged in (("changed code", macho(b"d" * 24, b"signature")), ("bytes in the filling", macho(b"c" * 24, b"signature", b"evil" * 2))):
        (signed / "veyq").write_bytes(forged)
        refused(what, lambda: ds.compare(staged, signed, ipa.PROFILES), "differs beyond its signature")
    pin = pathlib.Path(tmp) / "signer.json"
    pin.write_text(json.dumps({"team": TEAM}))
    refused("no store team", lambda: ipa.team(pin), "no Apple Team ID")
if ipa.team() == "" or not ipa.NAME.fullmatch("veyq-1.31-ios.ipa") or ipa.NAME.fullmatch("veyq-1.31.ipa"):
    failures.append("the committed store team or the package's name does not read")

if failures:
    print("IPA SIGN SELF-TEST FAILED:", *failures, sep="\n  - ")
    sys.exit(1)
print("ipa sign self-test OK")
