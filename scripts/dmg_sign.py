#!/usr/bin/env python3
"""Sign a release's Mac app with the project's Developer ID, and refuse anything but the tested payload under that signer
(ADR 0164 decision 4). `app-release.yml`'s `dmg-sign` job runs `sign` on a macOS runner; `app_release.py check` reads the
pinned team before a promotion writes anything; `src/mobile/apple/run.py dmg --smoke` runs `sign --throwaway` in Checks.

    python3 scripts/dmg_sign.py team                                          # the committed Team ID, refused while none
    python3 scripts/dmg_sign.py compare --unsigned <app> --signed <app>       # the payload rule, on any host
    python3 scripts/dmg_sign.py sign --dmg <unsigned dmg> --out <dir> [--throwaway]    # macOS only

**What "unchanged" means for a signed app.** Signing rewrites each executable and adds files, so the MSIX's "every byte
but the signature's" (ADR 0139 decision 7) is restated (ADR 0164 decision 4, measured 2026-12-17 on a Release build of
this tree): **compare** refuses unless the signed bundle has every path of the staged one with the same kind, mode and
symlink target; adds only a bundle's `_CodeSignature/` and, in the app, `Contents/embedded.provisionprofile`; every file
that is no Mach-O is byte-identical; and every Mach-O is equal once its signature is removed — both sides read up to
the signature's offset, without the code-signature load command and with `__LINKEDIT`'s two sizes zeroed (the fields a
signature of another size moves). The staged Mac app carries the linker's ad-hoc signature, which the same rule
removes; the iPhone's carries none. A universal binary is refused: the app is arm64 alone (`project.yml` `ARCHS`), and a fat file's rule is not
measured.

**The signer is pinned in the tree, its key is not.** `src/mobile/apple/release-signer.json` names the Apple team whose
Developer ID signs a release (`team`; while it is empty **team** refuses, and so does every release of the Apple
family). The certificate and its password reach the signing job only as secrets of the GitHub
environment `apple-signing` (VEYQ_APPLE_P12_BASE64, VEYQ_APPLE_P12_PASSWORD); without them **sign** refuses before it
touches anything. A release also carries the team's Developer ID provisioning profile (VEYQ_APPLE_PROFILE_BASE64), which
grants the Keychain group the device trust is kept in; **hold_profile** refuses one that is not this app's. After signing it refuses unless `codesign` verifies the app strictly, the leaf is a `Developer ID
Application` certificate and the app's `TeamIdentifier` is the pinned team.

**sign** mounts the staged DMG read-only, copies its one `veyq.app` out twice, signs one copy inside out — every nested
bundle (the embedded `VeyqCore.framework`) then the app with `src/mobile/apple/Veyq/Veyq.entitlements`, each
with the hardened runtime and a secure timestamp — in a keychain of its own made for this one run and deleted after,
holds it to the other copy by **compare**, and packs `<out>/<the DMG's name>`: the signed app beside an `Applications`
link, the image itself signed. A release's app is **notarized** before it is packed and the image after: Apple's notary
service accepts each (`notarytool`, with an App Store Connect API key: VEYQ_NOTARY_KEY_P8, VEYQ_NOTARY_KEY_ID,
VEYQ_NOTARY_ISSUER_ID), its ticket is stapled, so both open without the network, and Gatekeeper is asked. The app gets a
ticket of its own because a person drags it out of the image. Stapling adds `Contents/CodeResources` to it, which
**compare** then allows and nothing else. With
`--throwaway` the identity is a self-made code-signing certificate, made for the run and trusted nowhere, no timestamp,
no notarization and no team check: Checks' smoke start, and the stand-in the measurement used. What that proves and what it does not is
ADR 0164 decision 4's.

`scripts/dmg_sign_selftest.py` drives every refusal of **compare** and **team** on synthetic bundles, on any host.
"""
from __future__ import annotations  # `X | None` — the repo's scripts run on Python 3.9

import argparse
import base64
import dataclasses
import datetime
import json
import os
import pathlib
import plistlib
import re
import secrets
import shutil
import stat
import struct
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import repo_layout  # noqa: E402 - where the signer's pin and the entitlements live

SIGNER = repo_layout.MOBILE_APPLE / "release-signer.json"
ENTITLEMENTS = repo_layout.MOBILE_APPLE / "Veyq" / "Veyq.entitlements"
APP = "veyq.app"
BUNDLE_ID = "app.veyq"
PROFILE = "Contents/embedded.provisionprofile"
TICKET = "Contents/CodeResources"  # what stapling a notarization adds to an app
SIGNATURE_DIR = "_CodeSignature"
TEAM = re.compile(r"^[A-Z0-9]{10}$")

# Mach-O (ADR 0164 decision 4): 64-bit thin files only; the universal magics are named to refuse them.
MH_MAGIC_64 = 0xFEEDFACF
FAT_MAGICS = {0xCAFEBABE, 0xBEBAFECA, 0xCAFEBABF, 0xBFBAFECA}
LC_SEGMENT_64 = 0x19
LC_CODE_SIGNATURE = 0x1D


class Refused(Exception):
    """A signature or a payload this release may not carry; the message says why."""


# ---- the payload rule ----------------------------------------------------------------------------------------------

def macho_kind(data: bytes) -> str | None:
    """`thin` for a 64-bit little-endian Mach-O, `fat` for a universal one, None for anything else."""
    if len(data) < 4:
        return None
    if struct.unpack_from("<I", data)[0] == MH_MAGIC_64:
        return "thin"
    if struct.unpack_from(">I", data)[0] in FAT_MAGICS or struct.unpack_from("<I", data)[0] in FAT_MAGICS:
        return "fat"
    return None


def unsigned_image(data: bytes, name: str) -> bytes:
    """A thin Mach-O as it is without its signature: read up to the signature's offset, the code-signature command taken
    out of the load commands and `__LINKEDIT`'s `vmsize`/`filesize` zeroed. Either form is filled with zeros to the 16
    bytes a signature starts at. An iPhone executable built unsigned carries no signature at all where a Mac's has the
    linker's, so signing it adds that command (the last, 16 bytes in the room behind the others) and that filling
    (measured 2026-12-27, Xcode 27.3)."""
    ncmds, sizeofcmds = struct.unpack_from("<II", data, 16)
    out = bytearray(data)
    end = len(data)
    offset = 32  # mach_header_64
    if 32 + sizeofcmds > len(data):
        raise Refused(f"{name}: its load commands run past the file")
    for _ in range(ncmds):
        cmd, size = struct.unpack_from("<II", data, offset)
        if size < 8 or offset + size > 32 + sizeofcmds:
            raise Refused(f"{name}: a load command of {size} bytes at {offset} does not fit")
        if cmd == LC_CODE_SIGNATURE:
            dataoff, datasize = struct.unpack_from("<II", data, offset + 8)
            if dataoff + datasize != len(data):
                raise Refused(f"{name}: its signature ({dataoff}+{datasize}) does not end the file ({len(data)})")
            if size != 16 or offset + size != 32 + sizeofcmds:
                raise Refused(f"{name}: its signature's load command is not the last one, whose rule is not measured")
            end = dataoff
            struct.pack_into("<II", out, 16, ncmds - 1, sizeofcmds - size)
            out[offset:offset + size] = bytes(size)
        elif cmd == LC_SEGMENT_64 and data[offset + 8:offset + 24].rstrip(b"\0") == b"__LINKEDIT":
            # segment_command_64: vmaddr +24, vmsize +32, fileoff +40, filesize +48
            struct.pack_into("<Q", out, offset + 32, 0)
            struct.pack_into("<Q", out, offset + 48, 0)
        offset += size
    return bytes(out[:end]) + bytes(-end % 16)


def _entries(root: pathlib.Path) -> dict[str, os.stat_result]:
    return {p.relative_to(root).as_posix(): p.lstat() for p in sorted(root.rglob("*"))}


def _added_by_signing(rel: str, profiles: frozenset[str]) -> bool:
    return SIGNATURE_DIR in rel.split("/") or rel in profiles


def compare(unsigned: pathlib.Path, signed: pathlib.Path, profiles: frozenset[str] = frozenset({PROFILE})) -> int:
    """Refused unless `signed` is `unsigned` with signatures and the named provisioning `profiles` added and nothing else
    changed; returns the Mach-O count."""
    if not unsigned.is_dir() or not signed.is_dir():
        raise Refused(f"both must be app bundles: {unsigned}, {signed}")
    staged, made = _entries(unsigned), _entries(signed)
    already = sorted(r for r in staged if _added_by_signing(r, profiles))
    if already:
        raise Refused(f"the staged app is signed already: {', '.join(already[:3])}")
    missing = sorted(set(staged) - set(made))
    if missing:
        raise Refused(f"signing removed {', '.join(missing[:5])}")
    extra = sorted(r for r in set(made) - set(staged) if not _added_by_signing(r, profiles))
    if extra:
        raise Refused(f"signing added {', '.join(extra[:5])}, which is no signature")
    machos = 0
    for rel, before in staged.items():
        after = made[rel]
        if stat.S_IFMT(before.st_mode) != stat.S_IFMT(after.st_mode):
            raise Refused(f"{rel} changed its kind")
        if stat.S_IMODE(before.st_mode) != stat.S_IMODE(after.st_mode):
            raise Refused(f"{rel} changed its mode ({oct(stat.S_IMODE(before.st_mode))} → {oct(stat.S_IMODE(after.st_mode))})")
        if stat.S_ISLNK(before.st_mode):
            if os.readlink(unsigned / rel) != os.readlink(signed / rel):
                raise Refused(f"{rel} points elsewhere")
            continue
        if not stat.S_ISREG(before.st_mode):
            continue
        a, b = (unsigned / rel).read_bytes(), (signed / rel).read_bytes()
        kind = macho_kind(a)
        if kind == "fat" or macho_kind(b) == "fat":
            raise Refused(f"{rel} is a universal binary, whose rule is not measured (the app is arm64 alone)")
        if kind == "thin":
            if macho_kind(b) != "thin" or unsigned_image(a, rel) != unsigned_image(b, rel):
                raise Refused(f"{rel} differs beyond its signature")
            machos += 1
        elif a != b:
            raise Refused(f"{rel} changed, and it is no executable")
    if machos == 0:
        raise Refused("the app holds no executable")
    return machos


def team(path: pathlib.Path = SIGNER) -> str:
    """The Apple team whose Developer ID signs a release, as committed; refused while it is empty."""
    try:
        value = json.loads(path.read_text(encoding="utf-8")).get("team", "")
    except (OSError, ValueError) as e:
        raise Refused(f"{path.name} does not read: {e}") from e
    if not value:
        raise Refused(f"{path.name} names no Apple team yet: a release of the Apple family waits for the owner's "
                      "Developer ID (infra/README.md § Cutting a release)")
    if not TEAM.match(value):
        raise Refused(f"{path.name}'s team `{value}` is no Apple Team ID (ten capitals and digits)")
    return value


# ---- the provisioning profile ------------------------------------------------------------------------------------

@dataclasses.dataclass(frozen=True)
class Kind:
    """What a profile is made for: a store's names no device, a Developer ID's names every Mac."""
    name: str
    id_key: str  # the entitlement that names the app: the Mac's has Apple's prefix
    all_devices: bool


STORE = Kind("App Store", "application-identifier", False)
DEVELOPER_ID = Kind("Developer ID", "com.apple.application-identifier", True)
KEYCHAIN_GROUP = "app.veyq.shared"  # the group iOS shares with its extension, so both say one name


def team_entitlements(team_: str) -> dict:
    """What a release of the Mac app is signed with: the committed entitlements, and those the team's profile grants. The
    Keychain gives an app without them nothing, so it forgets the device at every start (ADR 0164's Consequences)."""
    return {**plistlib.loads(ENTITLEMENTS.read_bytes()), DEVELOPER_ID.id_key: f"{team_}.{BUNDLE_ID}",
            "com.apple.developer.team-identifier": team_, "keychain-access-groups": [f"{team_}.{KEYCHAIN_GROUP}"]}


def _grants(granted: object, asked: object) -> bool:
    if isinstance(asked, list):
        return isinstance(granted, list) and all(any(_grants(g, a) for g in granted) for a in asked)
    if isinstance(asked, str) and isinstance(granted, str) and granted.endswith("*"):
        return asked.startswith(granted[:-1])
    return type(granted) is type(asked) and granted == asked


def hold_profile(profile: dict, bundle_id: str, team_: str, signer: bytes, asked: dict, kind: Kind,
                 now: datetime.datetime | None = None) -> None:
    """Refused unless `profile` is this bundle's profile of `kind`, of the team, for `signer`, the certificate that signed.
    An entitlement under `com.apple.security.` is the app's own to claim, but for the app groups; no profile lists it."""
    now = now or datetime.datetime.now(datetime.timezone.utc).replace(tzinfo=None)
    name = f"the profile `{profile.get('Name')}` for {bundle_id}"
    if profile.get("TeamIdentifier") != [team_]:
        raise Refused(f"{name} is of team {profile.get('TeamIdentifier')}, not `{team_}`")
    granted = profile.get("Entitlements") or {}
    if granted.get(kind.id_key) != f"{team_}.{bundle_id}":
        raise Refused(f"{name} is made for `{granted.get(kind.id_key)}`")
    if "ProvisionedDevices" in profile or bool(profile.get("ProvisionsAllDevices")) != kind.all_devices or granted.get("get-task-allow"):
        raise Refused(f"{name} is no {kind.name} profile")
    if profile.get("ExpirationDate") is None or profile["ExpirationDate"] <= now:
        raise Refused(f"{name} expired on {profile.get('ExpirationDate')}: make it anew (infra/README.md § Cutting a release)")
    if signer not in (profile.get("DeveloperCertificates") or []):
        raise Refused(f"{name} does not name the certificate that signs")
    missing = sorted(k for k, v in asked.items() if not (k == "get-task-allow" and not v) and not _grants(granted.get(k), v)
                     and (not k.startswith("com.apple.security.") or k == "com.apple.security.application-groups"))
    if missing:
        raise Refused(f"{name} does not grant {', '.join(missing)}")


def read_profile(path: pathlib.Path) -> dict:
    return plistlib.loads(_run("security", "cms", "-D", "-i", str(path), quiet=True).encode())


def leaf_of(bundle: pathlib.Path, work: pathlib.Path) -> bytes:
    """The certificate that signed `bundle`."""
    _run("codesign", "-d", f"--extract-certificates={work}/signer", str(bundle))
    return (work / "signer0").read_bytes()


# ---- signing (macOS) -------------------------------------------------------------------------------------------------

def _run(*args: str, quiet: bool = False, piped: bytes | None = None) -> str:
    done = subprocess.run(list(args), capture_output=True, input=piped)
    done.stdout, done.stderr = done.stdout.decode(errors="replace"), done.stderr.decode(errors="replace")
    if done.returncode != 0:
        raise Refused(f"`{' '.join(args[:3])} …` failed: {(done.stderr or done.stdout).strip()[-600:]}")
    return done.stdout if quiet else done.stdout + done.stderr


class Keychain:
    """A keychain of this run alone, deleted on exit; its password random and never printed."""

    def __init__(self, directory: pathlib.Path):
        self.path = directory / "signing.keychain-db"
        self.password = secrets.token_hex(24)
        _run("security", "create-keychain", "-p", self.password, str(self.path))
        _run("security", "set-keychain-settings", str(self.path))  # no auto-lock during the run
        _run("security", "unlock-keychain", "-p", self.password, str(self.path))
        # `codesign --keychain` still looks an identity up through the user's search list: on the hosted runner's macOS 26
        # it found none while the keychain was not on it ("no identity found", Checks 2026-12-17), so the run's keychain
        # joins the list for the run and the list as it was is put back at close.
        self.searched = re.findall(r'"([^"]+)"', _run("security", "list-keychains", "-d", "user", quiet=True))
        _run("security", "list-keychains", "-d", "user", "-s", str(self.path), *self.searched)

    def take(self, p12: pathlib.Path, password: str, piped: bytes | None = None) -> str:
        """The one identity of the PKCS#12 at `p12`, or of `piped` where `p12` is `/dev/stdin`."""
        _run("security", "import", str(p12), "-k", str(self.path), "-P", password, "-f", "pkcs12", "-T", "/usr/bin/codesign",
             quiet=True, piped=piped)
        _run("security", "set-key-partition-list", "-S", "apple-tool:,apple:,codesign:", "-s", "-k", self.password,
             str(self.path), quiet=True)
        found = re.findall(r"^\s*\d+\) ([0-9A-F]{40}) \"([^\"]+)\"", _run("security", "find-identity", "-p", "codesigning",
                                                                          str(self.path)), re.M)
        names = {sha: name for sha, name in found}
        if len(names) != 1:
            raise Refused(f"the certificate holds {len(names)} code-signing identities, not one")
        return next(iter(names))

    def close(self) -> None:
        subprocess.run(["security", "list-keychains", "-d", "user", "-s", *self.searched], capture_output=True)
        subprocess.run(["security", "delete-keychain", str(self.path)], capture_output=True)


def throwaway_p12(directory: pathlib.Path) -> tuple[pathlib.Path, str]:
    """A self-made code-signing certificate for this run: the stand-in for Developer ID, trusted nowhere."""
    conf = directory / "cs.cnf"
    conf.write_text("[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=veyq throwaway (not Developer ID)\n"
                    "[ext]\nbasicConstraints=critical,CA:false\nkeyUsage=critical,digitalSignature\n"
                    "extendedKeyUsage=critical,codeSigning\n", encoding="utf-8")
    key, cert, p12 = directory / "key.pem", directory / "cert.pem", directory / "id.p12"
    _run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", str(key), "-out", str(cert), "-days", "2",
         "-config", str(conf))
    password = secrets.token_hex(16)
    legacy = ["-legacy"] if "LibreSSL" not in _run("openssl", "version") else []  # macOS reads only the legacy PKCS#12 MAC
    _run("openssl", "pkcs12", "-export", *legacy, "-inkey", str(key), "-in", str(cert), "-out", str(p12),
         "-passout", f"pass:{password}")
    key.unlink()
    return p12, password


def nested_bundles(app: pathlib.Path) -> list[pathlib.Path]:
    """Every bundle inside the app that is signed on its own, deepest first."""
    found = [p for p in app.rglob("*") if p.is_dir() and not p.is_symlink()
             and p.suffix in (".framework", ".appex", ".app", ".bundle", ".xpc")]
    return sorted(found, key=lambda p: len(p.parts), reverse=True)


def sign_app(app: pathlib.Path, keychain: Keychain, identity: str, throwaway: bool, entitlements: pathlib.Path) -> None:
    common = ["codesign", "--force", "--keychain", str(keychain.path), "--sign", identity, "--options", "runtime",
              "--timestamp=none" if throwaway else "--timestamp"]
    for bundle in nested_bundles(app):
        _run(*common, str(bundle))
    _run(*common, "--entitlements", str(entitlements), str(app))
    _run("codesign", "--verify", "--strict", "--deep", "--verbose=2", str(app))


def signer_of(app: pathlib.Path) -> tuple[str, list[str]]:
    shown = _run("codesign", "-d", "--verbose=4", str(app))
    teams = re.findall(r"^TeamIdentifier=(.+)$", shown, re.M)
    return (teams[0].strip() if teams else ""), re.findall(r"^Authority=(.+)$", shown, re.M)


def hold_signer(app: pathlib.Path, pinned: str) -> None:
    got, chain = signer_of(app)
    if not chain or not chain[0].startswith("Developer ID Application:"):
        raise Refused(f"the app's signer is `{chain[0] if chain else 'none'}`, not a Developer ID Application certificate")
    if got != pinned:
        raise Refused(f"the app is signed by team `{got}`, not the pinned `{pinned}`")


def pack(app: pathlib.Path, dmg: pathlib.Path, volume: str) -> None:
    """The DMG a person opens: the app beside a link to /Applications, compressed."""
    with tempfile.TemporaryDirectory() as tmp:
        stage = pathlib.Path(tmp) / "stage"
        stage.mkdir()
        _run("ditto", str(app), str(stage / APP))
        (stage / "Applications").symlink_to("/Applications")
        dmg.parent.mkdir(parents=True, exist_ok=True)
        if dmg.exists():
            dmg.unlink()
        _run("hdiutil", "create", "-quiet", "-volname", volume, "-srcfolder", str(stage), "-format", "UDZO",
             "-fs", "HFS+", str(dmg))


def unpack(dmg: pathlib.Path, into: pathlib.Path) -> pathlib.Path:
    """The DMG's one app, copied out of a read-only mount."""
    mount = into / "mount"
    mount.mkdir()
    _run("hdiutil", "attach", "-readonly", "-nobrowse", "-noautoopen", "-mountpoint", str(mount), str(dmg))
    try:
        apps = sorted(p.name for p in mount.iterdir() if p.suffix == ".app")
        if apps != [APP]:
            raise Refused(f"{dmg.name} holds {apps or 'no app'}, not exactly {APP}")
        out = into / "staged" / APP
        _run("ditto", str(mount / APP), str(out))
        return out
    finally:
        subprocess.run(["hdiutil", "detach", "-quiet", str(mount)], capture_output=True)


class Notary:
    """Apple's notary service through `notarytool`, asked with an App Store Connect API key, a file for this run alone."""

    def __init__(self, directory: pathlib.Path):
        key, key_id, issuer = (os.environ.get(f"VEYQ_NOTARY_{n}", "") for n in ("KEY_P8", "KEY_ID", "ISSUER_ID"))
        if not key or not key_id or not issuer:
            raise Refused("no notary key: VEYQ_NOTARY_KEY_P8, VEYQ_NOTARY_KEY_ID and VEYQ_NOTARY_ISSUER_ID are secrets of the "
                          "environment `apple-signing`, which the owner makes (infra/README.md § Cutting a release)")
        path = directory / "notary.p8"
        path.touch(mode=0o600)
        path.write_text(key.strip() + "\n", encoding="utf-8")
        self.access = ["--key", str(path), "--key-id", key_id, "--issuer", issuer]

    def _ask(self, *args: str) -> str:
        done = subprocess.run(["xcrun", "notarytool", *args, *self.access], capture_output=True, text=True)
        return done.stdout or done.stderr

    def accept(self, file: pathlib.Path) -> None:
        """Refused unless Apple accepts `file`; a refusal carries the service's own log."""
        said = self._ask("submit", str(file), "--wait", "--timeout", "30m", "--output-format", "json")
        try:
            answer = json.loads(said)
        except ValueError:
            answer = {}
        if answer.get("status") == "Accepted":
            print(f"dmg sign: Apple notarized {file.name} ({answer.get('id')})", flush=True)
            return
        log = self._ask("log", answer["id"]) if answer.get("id") else said
        raise Refused(f"Apple did not notarize {file.name}: {answer.get('status') or 'no answer'}\n{log.strip()[-3000:]}")


def staple(target: pathlib.Path, *gatekeeper: str) -> None:
    """The notarization's ticket fixed to `target`, so it opens without the network, and Gatekeeper's own word on it."""
    _run("xcrun", "stapler", "staple", "-q", str(target))
    _run("spctl", "--assess", *gatekeeper, str(target))


def sign(dmg: pathlib.Path, out: pathlib.Path, throwaway: bool) -> pathlib.Path:
    if sys.platform != "darwin":
        raise Refused("signing runs on macOS (codesign, hdiutil)")
    if not re.fullmatch(r"veyq-[0-9]+\.[0-9]+\.dmg", dmg.name):
        raise Refused(f"`{dmg.name}` is not a staged `veyq-<major>.<minor>.dmg`")
    pinned = None if throwaway else team()
    if not throwaway:
        blob, password = os.environ.get("VEYQ_APPLE_P12_BASE64", ""), os.environ.get("VEYQ_APPLE_P12_PASSWORD", "")
        profile = os.environ.get("VEYQ_APPLE_PROFILE_BASE64", "")
        if not blob or not password or not profile:
            raise Refused("no Developer ID: VEYQ_APPLE_P12_BASE64, VEYQ_APPLE_P12_PASSWORD and VEYQ_APPLE_PROFILE_BASE64 are "
                          "secrets of the environment `apple-signing`, which the owner makes (infra/README.md § Cutting a release)")
    with tempfile.TemporaryDirectory() as tmp:
        work = pathlib.Path(tmp)
        staged = unpack(dmg, work)
        notary = None if throwaway else Notary(work)
        signed = work / "signed" / APP
        _run("ditto", str(staged), str(signed))
        keychain = Keychain(work)
        try:
            if throwaway:
                p12, password = throwaway_p12(work)
                identity = keychain.take(p12, password)
            else:  # through a pipe: the certificate's key is never a file here
                identity = keychain.take(pathlib.Path("/dev/stdin"), password, base64.b64decode(blob, validate=True))
            entitlements = ENTITLEMENTS
            if not throwaway:
                asked = team_entitlements(pinned)
                entitlements = work / "entitlements.plist"
                entitlements.write_bytes(plistlib.dumps(asked))
                (signed / PROFILE).write_bytes(base64.b64decode(profile, validate=True))
            sign_app(signed, keychain, identity, throwaway, entitlements)
            machos = compare(staged, signed)
            if pinned is not None:
                hold_signer(signed, pinned)
                hold_profile(read_profile(signed / PROFILE), BUNDLE_ID, pinned, leaf_of(signed, work), asked, DEVELOPER_ID)
                sent = work / "veyq.zip"
                _run("ditto", "-c", "-k", "--keepParent", str(signed), str(sent))
                notary.accept(sent)
                staple(signed, "--type", "execute")
                compare(staged, signed, frozenset({PROFILE, TICKET}))
            target = out / dmg.name
            pack(signed, target, dmg.stem)
            _run("codesign", "--force", "--keychain", str(keychain.path), "--sign", identity,
                 "--timestamp=none" if throwaway else "--timestamp", str(target))
            if notary is not None:
                notary.accept(target)
                staple(target, "--type", "open", "--context", "context:primary-signature")
        finally:
            keychain.close()
        version = plistlib.loads((signed / "Contents" / "Info.plist").read_bytes())
        print(f"dmg sign: {target} — {machos} executables equal but for their signatures, every other file byte-identical; "
              f"{version.get('CFBundleShortVersionString')} ({version.get('CFBundleVersion')}), "
              f"{'a throwaway certificate' if throwaway else 'team ' + pinned}")
        return target


def main() -> int:
    parser = argparse.ArgumentParser(description="Sign the Mac app's DMG, holding its payload (ADR 0164 decision 4).")
    sub = parser.add_subparsers(dest="verb", required=True)
    sub.add_parser("team")
    c = sub.add_parser("compare")
    c.add_argument("--unsigned", type=pathlib.Path, required=True)
    c.add_argument("--signed", type=pathlib.Path, required=True)
    s = sub.add_parser("sign")
    s.add_argument("--dmg", type=pathlib.Path, required=True)
    s.add_argument("--out", type=pathlib.Path, required=True)
    s.add_argument("--throwaway", action="store_true")
    args = parser.parse_args()
    try:
        if args.verb == "team":
            print(team())
        elif args.verb == "compare":
            print(f"dmg sign: {compare(args.unsigned, args.signed)} executables equal but for their signatures, "
                  "every other file byte-identical")
        else:
            sign(args.dmg, args.out, args.throwaway)
    except Refused as e:
        print(f"dmg sign: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
