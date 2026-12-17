#!/usr/bin/env python3
"""Self-test of an app family's release (`scripts/app_release.py`, ADR 0165), offline: a fake git, registry and cosign,
one world in which the release holds, and one forged world per refusal. `app-release.yml`'s `check` job and
`checks.yml`'s `guards` job run it.

    python3 scripts/app_release_selftest.py

What it cannot see: GitHub, GHCR and Sigstore. That they answer as the fake does is the first run's to show.
"""
from __future__ import annotations

import hashlib
import json
import pathlib
import re
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import app_family  # noqa: E402
import app_release as ar  # noqa: E402
import promote  # noqa: E402
import snapshot  # noqa: E402

REG, REPO, COMMIT, OTHER = "ghcr.io/o", "o/veyq", "c" * 40, "d" * 40
AT = f"{REG}/{snapshot.APP_PACKAGE}"
FILES = {"linux": {"flatpak-x86_64": "veyq-1.87-x86_64.flatpak", "flatpak-aarch64": "veyq-1.87-aarch64.flatpak"},
         "windows": {"msix-x64": "veyq-1.87-x64.msix"}, "android": {"apk": "veyq-1.87.apk"},
         "apple": {"dmg": "veyq-1.87.dmg"}}
failures: list[str] = []


def artifact(title: str, layer: str, commit: str = COMMIT, kind: str = snapshot.APP_ARTIFACT_TYPE) -> str:
    return json.dumps({"mediaType": "application/vnd.oci.image.manifest.v1+json", "artifactType": kind,
                       "annotations": {"org.opencontainers.image.revision": f"sha-{commit}"},
                       "layers": [{"digest": layer, "annotations": {"org.opencontainers.image.title": title}}]})


class World:
    """Linux and Windows 1.87 at COMMIT on main, each with its draft beside the server's; a test forges one thing."""

    def __init__(self, family_under_test: str = "linux"):
        self.releases = [
            {"id": 1, "draft": True, "tag_name": "snapshot-1.900", "target_commitish": COMMIT, "body": "The server's."},
            {"id": 2, "draft": True, "tag_name": "linux-v1.87", "target_commitish": COMMIT, "body": "Notes."},
            {"id": 3, "draft": True, "tag_name": "windows-v1.87", "target_commitish": COMMIT, "body": "Notes."},
            {"id": 4, "draft": True, "tag_name": "apple-v1.87", "target_commitish": COMMIT, "body": "Notes."},
            {"id": 6, "draft": True, "tag_name": "android-v1.87", "target_commitish": COMMIT, "body": "Notes."},
            {"id": 5, "draft": False, "tag_name": "linux-v1.80", "target_commitish": OTHER, "body": ""}]
        self.major, self.ancestor, self.counted = 1, True, "1.87"
        self.tag_list = ["v1.900", "linux-v1.80", "android-v1.300"]
        self.signer_refusal = ""
        self.apple_signer_refusal = ""
        self.files = {family: dict(files) for family, files in FILES.items()}
        self.apk_signer_refusal = ""
        if family_under_test == "android":  # Linux's world holds a newer Android release, which is none of its business
            self.tag_list = ["v1.900", "android-v1.80"]
        self.registry: dict[str, str] = {}
        self.signed: set[str] = set()
        for files in FILES.values():
            for platform, name in files.items():
                self.put(platform, artifact(name, "sha256:" + hashlib.sha256(name.encode()).hexdigest()))

    def put(self, platform: str, raw: str, signed: bool = True) -> None:
        self.registry[f"{AT}:sha-{COMMIT}-{platform}"] = raw
        if signed:
            self.signed.add(f"{AT}@{promote.digest_of(raw)}")

    # the host interface
    def ref_major(self): return self.major
    def is_ancestor(self, commit): return self.ancestor
    def tags(self): return list(self.tag_list)
    def family_version(self, family, commit): return self.counted
    def family_name(self, family, commit): return family.capitalize()
    def family_packages(self, family, commit): return dict(self.files[family])
    def inspect(self, ref): return self.registry.get(ref)

    def verify_signature(self, ref, identity):
        accepts = re.search(identity, f"https://github.com/{REPO}/.github/workflows/publish.yml@refs/heads/main")
        return bool(accepts) and ref in self.signed

    def signer(self):
        if self.signer_refusal:
            raise promote.Refused(self.signer_refusal)

    def apple_signer(self):
        if self.apple_signer_refusal:
            raise promote.Refused(self.apple_signer_refusal)

    def apk_signer(self):
        if self.apk_signer_refusal:
            raise promote.Refused(self.apk_signer_refusal)


def run(world: World, family: str = "linux", ref: str = "main") -> ar.Plan:
    return ar.check(world, family=family, releases=world.releases, ref=ref, repository=REPO, registry=REG)


def refuses(what: str, world: World, says: str, family: str = "linux", ref: str = "main", drafts=(2,)) -> None:
    try:
        run(world, family, ref)
    except promote.Refused as e:
        if says not in str(e):
            failures.append(f"{what}: refused with {str(e)!r}, which does not say {says!r}")
        if sorted(e.drafts) != sorted(drafts):
            failures.append(f"{what}: the reason goes into drafts {e.drafts}, not {list(drafts)}")
        return
    failures.append(f"{what}: not refused")


plan = run(World())
if (plan.tag, plan.release_id, plan.commit, plan.version) != ("linux-v1.87", 2, COMMIT, "1.87"):
    failures.append(f"the Linux plan is {plan}")
if set(plan.packages) != set(FILES["linux"]) or set(plan.files) != set(FILES["linux"].values()):
    failures.append(f"the Linux plan carries {plan.packages} {plan.files}")
w = World(); w.signer_refusal = "no certificate"
run(w)  # another family's signer is none of Linux's business
if set(run(World(), "windows").files) != {"veyq-1.87-x64.msix"}:
    failures.append("the Windows plan does not carry the MSIX alone")
if set(run(World(), "apple").files) != {"veyq-1.87.dmg"}:
    failures.append("the Apple plan does not carry the DMG alone")
w = World(); w.apple_signer_refusal = "no team"
run(w, "windows")  # Apple's signer is none of Windows' business
if set(run(World("android"), "android").files) != {"veyq-1.87.apk"}:
    failures.append("the Android plan does not carry the APK alone")
w = World(); w.apk_signer_refusal = "no certificate"
run(w, "windows")  # Android's signer is none of Windows' business
w = World(); w.major = 2; w.releases[1]["tag_name"] = "linux-v1.87"
run(w, ref="release/1.x")
w = World(); w.registry[f"{AT}:1.87-flatpak-x86_64"] = w.registry[f"{AT}:sha-{COMMIT}-flatpak-x86_64"]
run(w)  # a run that failed half-way, run again

# 1. the draft
w = World(); w.releases = [r for r in w.releases if r["id"] != 2]
refuses("no draft of the family", w, "no draft release of linux", drafts=())
w = World(); w.releases.append({**w.releases[1], "id": 9, "tag_name": "linux-v1.86"})
refuses("two drafts of the family", w, "2 drafts of linux exist", drafts=(2, 9))
w = World(); w.releases[1]["body"] = "**Needs a note**\n\n- #1"
refuses("a draft that needs a note", w, "Needs a note")
# 2. the commit and the branch
w = World(); w.releases[1]["target_commitish"] = "main"
refuses("a draft on a branch", w, "not a full commit hash")
refuses("another branch", World(), "a release is promoted from", ref="feature")
w = World(); w.major = 2
refuses("a previous major from main", w, "`main` releases major 2")
w = World(); w.ancestor = False
refuses("a commit not on the branch", w, "is not on `main`")
# 3. the version
w = World(); w.counted = "1.88"
refuses("a tag that is not the count", w, "counts 1.88")
w = World(); w.tag_list.append("linux-v1.87")
refuses("the same version again", w, "not newer")
w = World(); w.tag_list.append("linux-v1.120")
refuses("a count that fell", w, "`linux-v1.120`")
# 4. the packages
w = World(); w.files["apple"] = {}
refuses("a family without a package", w, "has no package", family="apple", drafts=(4,))
# 5. each package
w = World(); del w.registry[f"{AT}:sha-{COMMIT}-flatpak-aarch64"]
refuses("a commit without a snapshot", w, "has no snapshot")
w = World(); w.put("flatpak-x86_64", artifact("veyq-1.86-x86_64.flatpak", "sha256:" + "1" * 64))
refuses("another version's file", w, "carrying ['veyq-1.86-x86_64.flatpak']")
w = World(); w.put("flatpak-x86_64", artifact("veyq-1.87-x86_64.flatpak", "sha256:" + "1" * 64, kind="x/y"))
refuses("an artifact of another type", w, "is a `x/y`")
w = World(); w.put("flatpak-x86_64", artifact("veyq-1.87-x86_64.flatpak", "sha256:" + "1" * 64, commit=OTHER))
refuses("another commit's package of the same version", w, f"made from `sha-{OTHER}`")
w = World(); w.signed.clear()
refuses("a package nobody signed", w, "does not verify as a snapshot")
w = World(); w.registry[f"{AT}:1.87-flatpak-x86_64"] = artifact("veyq-1.87-x86_64.flatpak", "sha256:" + "2" * 64)
refuses("a release name taken", w, "never replaced")
# 6. the signer
w = World(); w.signer_refusal = "veyq.cer is not committed"
refuses("Windows without its certificate", w, "not committed", family="windows", drafts=(3,))
w = World(); w.apple_signer_refusal = "release-signer.json names no Apple team yet"
refuses("Apple without its team", w, "names no Apple team", family="apple", drafts=(4,))
w = World("android"); w.apk_signer_refusal = "release-signer.der does not exist"
refuses("Android without its certificate", w, "does not exist", family="android", drafts=(6,))

# the identity: an app release's signature is nobody else's, and nobody else's is an app release's
app = re.compile(ar.identity("raddatzk/veyq"))
import subprocess  # noqa: E402
server = re.compile(next(line.split("=", 1)[1] for line in subprocess.run(
    [sys.executable, str(ar.ROOT / "scripts" / "promote.py"), "release-identity"], capture_output=True, text=True,
    check=True).stdout.splitlines() if line.startswith("identity=")))
at = "https://github.com/raddatzk/veyq/.github/workflows/{}@refs/heads/{}"
for branch in ("main", "release/1.x"):
    if not app.search(at.format("app-release.yml", branch)):
        failures.append(f"the app release identity rejects its own workflow on {branch}")
    if server.search(at.format("app-release.yml", branch)):
        failures.append(f"the server's release identity accepts app-release.yml on {branch}")
    for other in ("release.yml", "publish.yml", "archive.yml", "app-releaseXyml"):
        if app.search(at.format(other, branch)):
            failures.append(f"the app release identity accepts {other} on {branch}")
for wrong in (at.format("app-release.yml", "feature"), "https://evil.example/" + at.format("app-release.yml", "main"),
              at.format("app-release.yml", "main").replace("raddatzk/veyq", "raddatzk/veyq-fork"),
              at.format("app-release.yml", "main") + "x"):
    if app.search(wrong):
        failures.append(f"the app release identity accepts {wrong}")


# the manifest
def manifest(family: str, files: dict[str, bytes], staged: dict[str, bytes] | None = None) -> dict | str:
    with tempfile.TemporaryDirectory() as tmp:
        d, s = pathlib.Path(tmp) / "files", pathlib.Path(tmp) / "staged"
        d.mkdir(), s.mkdir()
        for name, body in files.items():
            (d / name).write_bytes(body)
        for name, body in (staged or {}).items():
            (s / name).write_bytes(body)
        try:
            return ar.manifest(d, ar.dataclasses.asdict(run(World(family), family)), s if staged is not None else None)
        except promote.Refused as e:
            return str(e)


tested = {name: name.encode() for name in FILES["linux"].values()}
good = manifest("linux", tested)
if not isinstance(good, dict) or (good["family"], good["release"], good["commit"]) != ("linux", "1.87", COMMIT) \
        or good["files"] != {n: hashlib.sha256(b).hexdigest() for n, b in tested.items()}:
    failures.append(f"the Linux manifest is {good}")
signed = {"veyq-1.87-x64.msix": b"the signed copy", "veyq.cer": b"der"}
if not isinstance(manifest("windows", signed), dict):
    failures.append(f"the signed MSIX with its certificate is refused: {manifest('windows', signed)}")
if not isinstance(manifest("apple", {"veyq-1.87.dmg": b"the signed image"}), dict):
    failures.append(f"the signed DMG is refused: {manifest('apple', {'veyq-1.87.dmg': b'the signed image'})}")
for what, got, says in (
    ("a Flatpak changed since the snapshot", manifest("linux", {**tested, "veyq-1.87-x86_64.flatpak": b"x"}), "the snapshot staged"),
    ("a missing file", manifest("linux", dict(list(tested.items())[:1])), "the release's files are"),
    ("a file too many", manifest("linux", {**tested, "notes.txt": b""}), "the release's files are"),
    ("an MSIX without its certificate", manifest("windows", {"veyq-1.87-x64.msix": b"unsigned"}), "the release's files are"),
    ("a DMG beside a file too many", manifest("apple", {"veyq-1.87.dmg": b"x", "veyq.cer": b"der"}), "the release's files are"),
):
    if not isinstance(got, str) or says not in got:
        failures.append(f"{what}: {got!r}, expected a refusal that says {says!r}")

# the signed APK: held once more to the staged bytes and the committed signer, outside the job that held the key
import apk_sign  # noqa: E402
compared: list[tuple[str, str, bytes]] = []


def fake_compare(staged_apk, signed_apk, cert):
    compared.append((staged_apk.read_bytes().decode(), signed_apk.read_bytes().decode(), cert))
    if signed_apk.read_bytes() != b"signed by us":
        raise apk_sign.Refused("not by the committed certificate")
    return "entries"


saved = apk_sign.compare, apk_sign.certificate
apk_sign.compare, apk_sign.certificate = fake_compare, lambda path=None: b"our certificate"
try:
    staged_apk = {"veyq-1.87.apk": b"veyq-1.87.apk"}  # the fake registry's layer digest is the sha256 of the file's name
    got = manifest("android", {"veyq-1.87.apk": b"signed by us"}, staged_apk)
    if not isinstance(got, dict) or set(got["files"]) != {"veyq-1.87.apk"} \
            or compared != [("veyq-1.87.apk", "signed by us", b"our certificate")]:
        failures.append(f"the signed APK is not held to the staged one and the certificate: {got}, {compared}")
    for what, got, says in (
        ("another key's APK", manifest("android", {"veyq-1.87.apk": b"signed by someone"}, staged_apk), "not by the committed"),
        ("an APK without its staged bytes", manifest("android", {"veyq-1.87.apk": b"signed by us"}), "the staged veyq-1.87.apk"),
        ("an APK held to other staged bytes", manifest("android", {"veyq-1.87.apk": b"signed by us"},
                                                       {"veyq-1.87.apk": b"rebuilt"}), "not the snapshot's"),
    ):
        if not isinstance(got, str) or says not in got:
            failures.append(f"{what}: {got!r}, expected a refusal that says {says!r}")
finally:
    apk_sign.compare, apk_sign.certificate = saved

if not app_family.TAG.match("linux-v1.87") or app_family.TAG.match("v1.87") or app_family.TAG.match("snapshot-1.87"):
    failures.append("an app family's tag is told apart from the server's wrongly")

if failures:
    print("APP RELEASE SELF-TEST FAILED:")
    for f in failures:
        print("  -", f)
    sys.exit(1)
print("app release self-test OK: one family's draft beside the others', each refusal named, the signature its own")
