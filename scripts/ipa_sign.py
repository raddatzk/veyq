#!/usr/bin/env python3
"""Sign the iPhone and iPad app for the App Store, holding its tested payload, and hand it to App Store Connect
(ADR 0164 decisions 4 to 6). `testflight.yml`'s `upload` job runs `sign`, then `upload`, on a macOS runner;
`src/mobile/apple/run.py ipa --smoke` runs `sign --throwaway` in Checks.

    python3 scripts/ipa_sign.py sign --ipa <staged ipa> --out <dir> [--throwaway]    # macOS only
    python3 scripts/ipa_sign.py upload --ipa <signed ipa>                            # macOS only

**sign** unpacks the staged, unsigned package twice, puts each bundle's provisioning profile into one copy (the app's
and its share extension's), signs that copy inside out with the project's Apple Distribution certificate, holds it to
the other by `dmg_sign.compare` — signatures and the two profiles added, no other byte changed — and packs it anew. The
rules of the keychain and of the payload are `dmg_sign.py`'s.

The signer is the team `store_team` of `src/mobile/apple/release-signer.json`. **A profile** is refused unless it is an
App Store one (no device list, not for every device, no debugger), of that team, for exactly the bundle it goes into,
not expired, made with the certificate that signs, and grants every entitlement the bundle asks for. The entitlements are
the committed ones (`Veyq-iOS.entitlements`, `VeyqShare.entitlements`) with the team filled in, and the four a store
build carries: the application's and the team's identifier, no debugger, and TestFlight's `beta-reports-active`.

Its secrets reach it by environment only, from the GitHub environment `app-store`: VEYQ_STORE_P12_BASE64,
VEYQ_STORE_P12_PASSWORD, VEYQ_STORE_PROFILE_APP_BASE64, VEYQ_STORE_PROFILE_SHARE_BASE64. With `--throwaway` a self-made
certificate signs and no profile goes in: the payload rule and the signing order on the built app, nothing Apple accepts.

**upload** has App Store Connect validate the package, then sends it (`xcrun altool`) with an API key:
VEYQ_ASC_KEY_P8, VEYQ_ASC_KEY_ID, VEYQ_ASC_ISSUER_ID. The key is a file for that call alone. What arrives is a build in
TestFlight; nothing here submits it to a review or gives it to anyone.

`scripts/ipa_sign_selftest.py` drives the refusals on synthetic packages and profiles, on any host.
"""
from __future__ import annotations  # `X | None` — the repo's scripts run on Python 3.9

import argparse
import base64
import datetime
import json
import os
import pathlib
import plistlib
import re
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import dmg_sign  # noqa: E402 - the payload rule, the keychain, the throwaway certificate
import repo_layout  # noqa: E402 - where the entitlements live

Refused = dmg_sign.Refused
APP = dmg_sign.APP
SHARE = f"{APP}/PlugIns/VeyqShare.appex"
PROFILE = "embedded.mobileprovision"
NAME = re.compile(r"veyq-([0-9]+\.[0-9]+)-ios\.ipa")
APPLE_ID = "6852710509"  # the app's record in App Store Connect
# Per bundle, by its path under `Payload/`: its id, the entitlements it asks for, the secret that holds its profile.
BUNDLES = {
    SHARE: ("app.veyq.share", repo_layout.MOBILE_APPLE / "VeyqShare" / "VeyqShare.entitlements", "VEYQ_STORE_PROFILE_SHARE_BASE64"),
    APP: ("app.veyq", repo_layout.MOBILE_APPLE / "Veyq" / "Veyq-iOS.entitlements", "VEYQ_STORE_PROFILE_APP_BASE64"),
}
PROFILES = frozenset(f"{bundle[len(APP) + 1:]}/{PROFILE}".lstrip("/") for bundle in BUNDLES)


def team(path: pathlib.Path = dmg_sign.SIGNER) -> str:
    value = json.loads(path.read_text(encoding="utf-8")).get("store_team", "")
    if not dmg_sign.TEAM.match(value):
        raise Refused(f"{path.name}'s store_team `{value}` is no Apple Team ID (ten capitals and digits)")
    return value


def entitlements(bundle_id: str, committed: bytes, team_: str) -> dict:
    """What a store build of the bundle is signed with: the committed entitlements and the store's four."""
    asked = plistlib.loads(committed.replace(b"$(AppIdentifierPrefix)", team_.encode() + b"."))
    if b"$(" in plistlib.dumps(asked):
        raise Refused(f"{bundle_id}'s entitlements hold a build setting nobody filled in")
    return {**asked, "application-identifier": f"{team_}.{bundle_id}", "com.apple.developer.team-identifier": team_,
            "get-task-allow": False, "beta-reports-active": True}


def _grants(granted: object, asked: object) -> bool:
    if isinstance(asked, list):
        return isinstance(granted, list) and all(any(_grants(g, a) for g in granted) for a in asked)
    if isinstance(asked, str) and isinstance(granted, str) and granted.endswith("*"):
        return asked.startswith(granted[:-1])
    return type(granted) is type(asked) and granted == asked


def hold_profile(profile: dict, bundle_id: str, team_: str, signer: bytes, asked: dict, now: datetime.datetime) -> None:
    """Refused unless `profile` is this bundle's App Store profile, of the team, for `signer`, the certificate that signed."""
    name = f"the profile `{profile.get('Name')}` for {bundle_id}"
    if profile.get("TeamIdentifier") != [team_]:
        raise Refused(f"{name} is of team {profile.get('TeamIdentifier')}, not `{team_}`")
    granted = profile.get("Entitlements") or {}
    if granted.get("application-identifier") != f"{team_}.{bundle_id}":
        raise Refused(f"{name} is made for `{granted.get('application-identifier')}`")
    if "ProvisionedDevices" in profile or profile.get("ProvisionsAllDevices") or granted.get("get-task-allow"):
        raise Refused(f"{name} is no App Store profile (it names devices, all devices or a debugger)")
    if profile.get("ExpirationDate") is None or profile["ExpirationDate"] <= now:
        raise Refused(f"{name} expired on {profile.get('ExpirationDate')}: make it anew (infra/README.md § Cutting a release)")
    if signer not in (profile.get("DeveloperCertificates") or []):
        raise Refused(f"{name} does not name the certificate that signs")
    missing = sorted(k for k, v in asked.items() if not (k == "get-task-allow" and not v) and not _grants(granted.get(k), v))
    if missing:
        raise Refused(f"{name} does not grant {', '.join(missing)}")


def unpack(ipa: pathlib.Path, into: pathlib.Path) -> pathlib.Path:
    dmg_sign._run("ditto", "-x", "-k", str(ipa), str(into))
    found = sorted(p.relative_to(into).as_posix() for p in into.glob("*")) + sorted(p.name for p in (into / "Payload").glob("*"))
    if found != ["Payload", APP]:
        raise Refused(f"{ipa.name} holds {found}, not Payload/{APP} alone")
    return into / "Payload" / APP


def pack(app: pathlib.Path, ipa: pathlib.Path) -> None:
    """`Payload/<app>` as the ZIP App Store Connect takes, without the Mac's own file attributes."""
    with tempfile.TemporaryDirectory() as tmp:
        payload = pathlib.Path(tmp) / "Payload"
        dmg_sign._run("ditto", "--norsrc", "--noextattr", "--noqtn", str(app), str(payload / APP))
        ipa.parent.mkdir(parents=True, exist_ok=True)
        ipa.unlink(missing_ok=True)
        dmg_sign._run("ditto", "-c", "-k", "--norsrc", "--noextattr", "--noqtn", "--keepParent", str(payload), str(ipa))


def _secret(name: str) -> str:
    value = os.environ.get(name, "")
    if not value:
        raise Refused(f"{name} is not set: it is a secret of the environment `app-store`, which the owner makes "
                      "(infra/README.md § Cutting a release)")
    return value


def sign(ipa: pathlib.Path, out: pathlib.Path, throwaway: bool) -> pathlib.Path:
    if sys.platform != "darwin":
        raise Refused("signing runs on macOS (codesign, security)")
    if not NAME.fullmatch(ipa.name):
        raise Refused(f"`{ipa.name}` is not a staged `veyq-<major>.<minor>-ios.ipa`")
    team_ = "THROWAWAY0" if throwaway else team()
    given = {} if throwaway else {b: base64.b64decode(_secret(secret), validate=True) for b, (_, _, secret) in BUNDLES.items()}
    blob, password = ("", "") if throwaway else (_secret("VEYQ_STORE_P12_BASE64"), _secret("VEYQ_STORE_P12_PASSWORD"))
    with tempfile.TemporaryDirectory() as tmp:
        work = pathlib.Path(tmp)
        staged, signed = unpack(ipa, work / "staged"), unpack(ipa, work / "signed")
        nested = {p.relative_to(signed.parent).as_posix() for p in dmg_sign.nested_bundles(signed) if p.suffix != ".bundle"}
        if nested != set(BUNDLES) - {APP}:
            raise Refused(f"the app embeds {sorted(nested)}, not {sorted(set(BUNDLES) - {APP})}: each embedded bundle needs its own signature")
        keychain = dmg_sign.Keychain(work)
        try:
            if throwaway:
                p12, password = dmg_sign.throwaway_p12(work)
                identity = keychain.take(p12, password)
            else:  # through a pipe: the certificate's key is never a file here
                identity = keychain.take(pathlib.Path("/dev/stdin"), password, base64.b64decode(blob, validate=True))
            for bundle, (bundle_id, committed, _) in BUNDLES.items():  # the extension, then the app around it
                target = signed.parent / bundle
                said = plistlib.loads((target / "Info.plist").read_bytes()).get("CFBundleIdentifier")
                if said != bundle_id:
                    raise Refused(f"{bundle} is `{said}`, not {bundle_id}")
                asked = entitlements(bundle_id, committed.read_bytes(), team_)
                if not throwaway:
                    (target / PROFILE).write_bytes(given[bundle])  # holds no key; every copy of the app carries it
                wants = work / "entitlements.plist"
                wants.write_bytes(plistlib.dumps(asked))
                dmg_sign._run("codesign", "--force", "--keychain", str(keychain.path), "--sign", identity,
                              "--timestamp=none", "--generate-entitlement-der", "--entitlements", str(wants), str(target))
                if not throwaway:  # held once the bundle names its signer: nothing leaves before
                    dmg_sign._run("codesign", "-d", f"--extract-certificates={work}/signer", str(target))
                    profile = plistlib.loads(dmg_sign._run("security", "cms", "-D", "-i", str(target / PROFILE), quiet=True).encode())
                    hold_profile(profile, bundle_id, team_, (work / "signer0").read_bytes(), asked,
                                 datetime.datetime.now(datetime.timezone.utc).replace(tzinfo=None))
            dmg_sign._run("codesign", "--verify", "--strict", "--deep", "--verbose=2", str(signed))
            machos = dmg_sign.compare(staged, signed, frozenset() if throwaway else PROFILES)
            if not throwaway:
                got, chain = dmg_sign.signer_of(signed)
                if got != team_ or not chain or not chain[0].startswith(("Apple Distribution:", "iPhone Distribution:")):
                    raise Refused(f"the app is signed by `{chain[0] if chain else 'nobody'}` of team `{got}`, not by an Apple Distribution certificate of `{team_}`")
            pack(signed, out / ipa.name)
        finally:
            keychain.close()
    print(f"ipa sign: {out / ipa.name} — {machos} executables equal but for their signatures, every other file byte-identical, "
          f"{'a throwaway certificate' if throwaway else 'team ' + team_}")
    return out / ipa.name


def upload(ipa: pathlib.Path) -> None:
    key, key_id, issuer = _secret("VEYQ_ASC_KEY_P8"), _secret("VEYQ_ASC_KEY_ID"), _secret("VEYQ_ASC_ISSUER_ID")
    with tempfile.TemporaryDirectory() as tmp:
        p8 = pathlib.Path(tmp) / "key.p8"
        p8.touch(mode=0o600)
        p8.write_text(key.strip() + "\n", encoding="utf-8")
        for verb in ("--validate-app", "--upload-package"):
            print(f"+ altool {verb} {ipa.name}", flush=True)
            done = subprocess.run(["xcrun", "altool", verb, str(ipa), "--api-key", key_id, "--api-issuer", issuer,
                                   "--p8-file-path", str(p8)])
            if done.returncode != 0:
                raise Refused(f"App Store Connect did not take {ipa.name} (altool {verb}, above)")
    print(f"ipa upload: {ipa.name} is with App Store Connect, which processes it and lists it at "
          f"https://appstoreconnect.apple.com/apps/{APPLE_ID}/testflight/ios")


def main() -> int:
    parser = argparse.ArgumentParser(description="Sign the iPhone and iPad app and hand it to App Store Connect (ADR 0164).")
    sub = parser.add_subparsers(dest="verb", required=True)
    s = sub.add_parser("sign")
    s.add_argument("--ipa", type=pathlib.Path, required=True)
    s.add_argument("--out", type=pathlib.Path, required=True)
    s.add_argument("--throwaway", action="store_true")
    sub.add_parser("upload").add_argument("--ipa", type=pathlib.Path, required=True)
    args = parser.parse_args()
    try:
        sign(args.ipa, args.out, args.throwaway) if args.verb == "sign" else upload(args.ipa)
    except (Refused, ValueError) as e:  # ValueError: a secret that is no base64
        print(f"ipa {args.verb}: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
