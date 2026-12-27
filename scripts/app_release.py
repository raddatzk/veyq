#!/usr/bin/env python3
"""Release one app family from a snapshot: every check that decides it, and the release's files (ADR 0165 decisions 4
and 5). `.github/workflows/app-release.yml` runs it; the server's release is `scripts/promote.py`'s.

    python3 scripts/app_release.py check --family <family> --releases <jsonl> --ref <branch> \\
        --repository <owner/repo> --registry ghcr.io/<owner> --out <dir>
    python3 scripts/app_release.py manifest --dir <files> --plan <dir>/plan.json --staged <packages>
                                                                                     # writes <files>/manifest.json
    python3 scripts/app_release.py identity --repository <owner/repo>               # the issuer and the signer's identity

A **draft** waits on the release page, written by `publish.yml`'s `release-draft` (`scripts/release_notes.py`) on the
tag the release will get, `<family>-v<major>.<minor>`, its target the snapshot's commit. The owner reads it and runs the
workflow with the family. The tag does not exist until the workflow sets it.

**check** refuses unless every one of these holds, in this order (each refusal names what it saw):

  1. **Exactly one draft of the family exists**, and its notes list nothing under **Needs a note**. Another line's
     drafts, the server's included, are not this run's business.
  2. **The draft's target is a full commit hash**, on the run's branch, and the branch may release the major: `main` the
     one `VERSION` holds there, `release/<major>.x` its own (`promote.check_branch`).
  3. **The version is the commit's count** (`app_family.version`, read from that commit's own families' file) and
     **newer than the family's last release** of the major (`app_family.newer`). A path that left the families' file and
     took its commits with it is stopped here.
  4. **The family has packages** at that commit, but those a store alone gets (`store` in the families' file). One without (ADR 0164 is not built for it yet) has no release.
  5. **Each package is the snapshot's**: `veyq-apps:sha-<commit>-<platform>` is one artifact of
     `snapshot.APP_ARTIFACT_TYPE`, made from that commit (its revision annotation), carrying exactly the file of this
     version, and signed under the SNAPSHOT identity (`publish.yml`). `publish.yml` signs only what a green Checks run
     staged, so this is also the check that the commit was tested (ADR 0165 decision 5). The release name
     `<version>-<platform>` is absent or already this artifact (a run that failed half-way, run again).
  6. **For Windows and Android, the signer is committed** (`scripts/msix_sign.py certificate`, `scripts/apk_sign.py
     certificate`), before anything is written; **for Apple, the team** whose Developer ID signs (`scripts/dmg_sign.py
     team`): empty until the owner's account exists, so every Apple release refuses here until then.

It writes `plan.json` and, on a refusal, `refusal.txt`; `notify.json` names the drafts to write the reason into.

**manifest** holds the files to the plan and writes the family's own `manifest.json`: family, release, commit, date and
each file's sha256. The files are exactly the planned packages and, for Windows, `veyq.cer`; a Flatpak's sha256 is the
staged one, byte for byte (the MSIX is its signed copy, which `msix_sign.py` held to the staged one; the DMG is a new
image around the signed app, which `dmg_sign.py` held to the staged app, every byte but the signatures'). The APK is its
signed copy too, and is held once more here, outside the job that held the key: `apk_sign.compare` against the staged
APK (`--staged`, the snapshot's bytes) and the committed certificate, so no other key's signature is ever named.

Its limits are `promote.py`'s: the registry is read through Docker Buildx and cosign, and only a "not found" reads as
absent. `scripts/app_release_selftest.py` drives every refusal through a fake registry and git.
"""
from __future__ import annotations  # `X | None` — the repo's scripts run on Python 3.9

import argparse
import dataclasses
import datetime
import hashlib
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import app_family  # noqa: E402 - the count, the packages
import promote  # noqa: E402 - the host (git, the registry, cosign), the branch rule, the snapshot's identity
import snapshot  # noqa: E402 - the package's name and its artifact type

WORKFLOW = ".github/workflows/app-release.yml"
MANIFEST = "manifest.json"
COMMIT = re.compile(r"^[0-9a-f]{40}$")
Refused = promote.Refused


def identity(repository: str) -> str:
    """The certificate identity an APP RELEASE is signed with: this repository's `app-release.yml` on a branch that
    releases. Never `release.yml`'s, so no app's manifest verifies as the server's, nor the other way round."""
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repository):
        raise Refused(f"`{repository}` is not an `<owner>/<repository>`")
    path = f"{repository}/{WORKFLOW}".replace(".", r"\.")  # nothing else in either is special in an expression
    return rf"^https://github\.com/{path}@refs/heads/(main|release/[0-9]+\.x)$"


@dataclasses.dataclass
class Plan:
    release_id: int
    family: str
    name: str  # the family's name for a person
    tag: str
    commit: str
    version: str
    packages: dict[str, str]  # platform -> the snapshot's artifact digest
    files: dict[str, str]  # file name -> its sha256 as staged


def choose_draft(releases: list[dict], family: str) -> dict:
    drafts = [r for r in releases if r.get("draft")
              and (m := app_family.TAG.match(str(r.get("tag_name") or ""))) and m.group(1) == family]
    if not drafts:
        raise Refused(f"there is no draft release of {family}. Publish writes one when {family} has something new since "
                      f"its last release: run it, read the draft, then run this workflow.")
    if len(drafts) > 1:
        raise Refused(f"{len(drafts)} drafts of {family} exist ({', '.join(sorted(str(d['tag_name']) for d in drafts))}); "
                      f"a run releases exactly one. Delete the others and run this workflow again.",
                      [int(d["id"]) for d in drafts])
    if promote.NEEDS_A_NOTE.search(str(drafts[0].get("body") or "")):
        raise Refused("the draft still has a **Needs a note** section. Edit the draft: put the notes in its place, then "
                      "run this workflow again.", [int(drafts[0]["id"])])
    return drafts[0]


def snapshot_package(host, *, at: str, commit: str, platform: str, want: str, repository: str) -> tuple[str, str]:
    """The snapshot's one artifact of `platform` at `commit`: its digest and its file's, refused unless it carries exactly
    `want`, was made from that commit and is signed as a snapshot (check 5)."""
    raw = host.inspect(f"{at}:sha-{commit}-{platform}")
    if raw is None:
        raise Refused(f"{at}:sha-{commit}-{platform} does not exist — {commit} has no snapshot, which publish.yml's "
                      f"weekly schedule or a dispatch of it makes")
    digest = promote.digest_of(raw)
    try:
        doc = json.loads(raw)
    except ValueError:
        doc = {}
    doc = doc if isinstance(doc, dict) else {}
    layers = doc.get("layers") or []
    titles = [str(((x or {}).get("annotations") or {}).get("org.opencontainers.image.title")) for x in layers]
    if doc.get("artifactType") != snapshot.APP_ARTIFACT_TYPE or titles != [want]:
        raise Refused(f"{at}@{digest} is a `{doc.get('artifactType')}` carrying {titles}, not one "
                      f"`{snapshot.APP_ARTIFACT_TYPE}` carrying `{want}`")
    revision = (doc.get("annotations") or {}).get("org.opencontainers.image.revision")
    if revision != f"sha-{commit}":
        raise Refused(f"{at}@{digest} was made from `{revision}`, not from {commit}")
    if not host.verify_signature(f"{at}@{digest}", promote.snapshot_identity(repository)):
        raise Refused(f"{at}@{digest} does not verify as a snapshot of this repository (`publish.yml` on a "
                      f"publishing branch), so nothing says it was tested")
    return digest, str(layers[0].get("digest"))


def check(host, *, family: str, releases: list[dict], ref: str, repository: str, registry: str) -> Plan:
    draft = choose_draft(releases, family)
    try:
        return _check(host, draft, family=family, ref=ref, repository=repository, registry=registry)
    except app_family.FamilyError as e:
        raise Refused(str(e), [int(draft["id"])])
    except Refused as e:
        raise Refused(str(e), e.drafts or [int(draft["id"])])


def _check(host, draft: dict, *, family: str, ref: str, repository: str, registry: str) -> Plan:
    tag = str(draft["tag_name"])
    version = tag.split("-v", 1)[1]
    commit = str(draft.get("target_commitish") or "")
    if not COMMIT.match(commit):
        raise Refused(f"the draft's target is `{commit}`, not a full commit hash — a draft names the snapshot it "
                      f"releases. Delete it and run Publish, which writes one that does.")
    promote.check_branch(ref, host.ref_major(), int(version.split(".")[0]))
    if not host.is_ancestor(commit):
        raise Refused(f"{commit} is not on `{ref}`; a release is promoted on the branch its snapshot was published from")
    counted = host.family_version(family, commit)
    if counted != version:
        raise Refused(f"the draft is on `{tag}`, and {family} counts {counted} at {commit} — the tag was set by hand or "
                      f"its target moved")
    app_family.newer(family, version, host.tags())

    packages = host.family_packages(family, commit)
    if not packages:
        raise Refused(f"{family} has no package at {commit} ({app_family.FILE}), so there is nothing to release")
    digests: dict[str, str] = {}
    files: dict[str, str] = {}
    for platform, want in packages.items():
        at = f"{registry}/{snapshot.APP_PACKAGE}"
        digest, layer = snapshot_package(host, at=at, commit=commit, platform=platform, want=want, repository=repository)
        taken = host.inspect(f"{at}:{version}-{platform}")
        if taken is not None and promote.digest_of(taken) != digest:
            raise Refused(f"{at}:{version}-{platform} already names {promote.digest_of(taken)}, not this snapshot's — a "
                          f"release name is never replaced")
        digests[platform] = digest
        files[want] = layer
    if any(name.endswith(".msix") for name in files):
        host.signer()
    if any(name.endswith(".apk") for name in files):
        host.apk_signer()
    if any(name.endswith(".dmg") for name in files):
        host.apple_signer()
    return Plan(int(draft["id"]), family, host.family_name(family, commit), tag, commit, version, digests, files)


def manifest(directory: pathlib.Path, plan: dict, staged: pathlib.Path | None = None) -> dict:
    """The family's manifest over the files in `directory`, refused unless they are the planned ones; a signed APK is
    held to the staged one in `staged` and to the committed signer."""
    import apk_sign
    import msix_sign
    planned = dict(plan["files"])
    want = set(planned) | ({msix_sign.CERTIFICATE_ASSET} if any(n.endswith(".msix") for n in planned) else set())
    found = {p.name for p in directory.iterdir()}
    if found != want:
        raise Refused(f"the release's files are {sorted(found)}, not {sorted(want)}")
    sums = {name: hashlib.sha256((directory / name).read_bytes()).hexdigest() for name in sorted(found)}
    for name, want in planned.items():
        # the MSIX and the DMG are the signed copies, which msix_sign.py and dmg_sign.py held to the staged ones; the
        # APK is held here once more; everything else is the tested bytes
        if name.endswith(".apk"):
            source = (staged or directory / "-") / name
            if not source.is_file() or f"sha256:{hashlib.sha256(source.read_bytes()).hexdigest()}" != want:
                raise Refused(f"the staged {name} the signed APK is held to is not the snapshot's ({want})")
            try:
                apk_sign.compare(source, directory / name, apk_sign.certificate())
            except apk_sign.Refused as e:
                raise Refused(str(e))
        elif not name.endswith((".msix", ".dmg")) and f"sha256:{sums[name]}" != want:
            raise Refused(f"{name} hashes to sha256:{sums[name]}, the snapshot staged {want}")
    return {"family": plan["family"], "release": plan["version"], "commit": plan["commit"],
            "date": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d"), "files": sums}


class Host(promote.Host):
    def tags(self) -> list[str]:
        return self._run("git", "tag", "--list").stdout.split()

    def family_version(self, family: str, commit: str) -> str:
        return app_family.version(family, ROOT, commit)

    def family_name(self, family: str, commit: str) -> str:
        return app_family.families(ROOT, commit)["families"][family]["name"]

    def family_packages(self, family: str, commit: str) -> dict[str, str]:
        return {platform: file for platform, (file, _) in app_family.packages(family, ROOT, commit, store=False).items()}

    def signer(self) -> None:
        import msix_sign
        try:
            msix_sign.certificate()
        except msix_sign.Refused as e:
            raise Refused(str(e))

    def apk_signer(self) -> None:
        import apk_sign
        try:
            apk_sign.certificate()
        except apk_sign.Refused as e:
            raise Refused(str(e))

    def apple_signer(self) -> None:
        import dmg_sign
        try:
            dmg_sign.team()
        except dmg_sign.Refused as e:
            raise Refused(str(e))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)
    c = sub.add_parser("check")
    for name in ("--family", "--ref", "--repository", "--registry"):
        c.add_argument(name, required=True)
    c.add_argument("--releases", required=True, type=pathlib.Path)
    c.add_argument("--out", required=True, type=pathlib.Path)
    m = sub.add_parser("manifest")
    m.add_argument("--dir", required=True, type=pathlib.Path)
    m.add_argument("--plan", required=True, type=pathlib.Path)
    m.add_argument("--staged", type=pathlib.Path, default=None)
    sub.add_parser("identity").add_argument("--repository", required=True)
    args = parser.parse_args()
    try:
        if args.command == "identity":
            print(f"issuer={promote.OIDC_ISSUER}")
            print(f"identity={identity(args.repository)}")
            return 0
        if args.command == "manifest":
            doc = manifest(args.dir, json.loads(args.plan.read_text()), args.staged)
            (args.dir / MANIFEST).write_text(json.dumps(doc, indent=2) + "\n")
            print(f"{MANIFEST}: {doc['family']} {doc['release']}, {len(doc['files'])} file(s)")
            return 0
    except Refused as e:
        print(f"app release: {e}", file=sys.stderr)
        return 1

    args.out.mkdir(parents=True, exist_ok=True)
    host = Host(args.registry)
    try:
        plan = check(host, family=args.family, releases=promote.read_releases(args.releases), ref=args.ref,
                     repository=args.repository, registry=args.registry)
    except Refused as e:
        print(f"app release: REFUSED — {e}", file=sys.stderr)
        (args.out / "refusal.txt").write_text(str(e) + "\n")
        (args.out / "notify.json").write_text(json.dumps(e.drafts) + "\n")
        return 1
    finally:
        host.close()
    (args.out / "plan.json").write_text(json.dumps(dataclasses.asdict(plan), indent=2) + "\n")
    (args.out / "notify.json").write_text(json.dumps([plan.release_id]) + "\n")
    print(f"app release: {plan.commit} may become {plan.tag}: {', '.join(plan.files)}")
    promote.write_output(version=plan.version, tag=plan.tag, commit=plan.commit, name=plan.name,
                         release_id=plan.release_id, msix=str(any(n.endswith(".msix") for n in plan.files)).lower(),
                         apk=str(any(n.endswith(".apk") for n in plan.files)).lower(),
                         dmg=str(any(n.endswith(".dmg") for n in plan.files)).lower())
    return 0


if __name__ == "__main__":
    sys.exit(main())
