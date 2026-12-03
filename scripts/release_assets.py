#!/usr/bin/env python3
"""Produce one veyq release as files, in the mirror layout `veyqctl` reads (ADR 0096).

    python3 scripts/release_assets.py <out> --app <ref> --admin <ref> [--tools <ref>] [--unscheduled] \\
        [--app-file <file> …]
    python3 scripts/release_assets.py --major-entry <release>   # what the tools image bakes as its major entry
    python3 scripts/release_assets.py --asset-set <out>/<tag>   # the hash of a produced release's asset set

writes, for the release the tree names (`v<major>.<minor>`, counted the way the pipeline's version step counts it):

    <out>/releases.json           every release in <out>: tag, date, prerelease flag, manifest — merged, never replaced
    <out>/<tag>/manifest.json     release, date, the images, unscheduled, majorEntry, every asset with its sha256,
                                  and — when a release carries them — every app file with its sha256 under `apps`
    <out>/<tag>/<asset>           the recipe set, and the tools that operate it
    <out>/<tag>/<app file>        the desktop apps' packages and the MSIX's certificate (`--app-file`, ADR 0139)

The same three questions — which releases exist, what does one's manifest say, give me one asset — are answered
by a local directory, an HTTP mirror and the GitHub Releases adapter alike, so the stack lane and the self-test run
the resolver an operator runs. A release is immutable: a `<tag>` already in `<out>` is refused, not overwritten.

**The recipe set is derived, never listed.** It is the production compose file, the `.env` template beside it,
and every file the compose file reads relative to itself — the spellings Compose has for that: a service's
`volumes` (short syntax and long-form `type: bind`), `env_file` (a string, a list, `{path: …}`), `label_file`,
and the top-level `configs.*.file` / `secrets.*.file`. The derivation refuses what it cannot resolve without an
operator's environment or another file: a `${…}` in such a path, a `../`, a top-level `include:`, a service's
`extends`. And it refuses a path with a directory in it, because a GitHub Release asset is a flat name — the
recipe reads only files beside it — and a name GitHub would not publish as given: it renames a leading or trailing
period and other special characters, so `./.htpasswd` would be published as a file the recipe does not read. The
`.env` template is the one asset named apart from its file, `env.example`, for that reason; nothing reads it by name
but `veyqctl`. Listing the set is how the in-image recipe lost `garage.toml` (ADR 0096):
the compose file read it, and the two `COPY` lines that carried the recipe did not know.

`scripts/validate_release_identity.py` assertion 4 holds the producer to this derivation: it runs the carry
step into a scratch directory and requires every derived file there, byte-identical to the tree.

**The publish uploads `<out>/<tag>/` whole** (`release.yml`'s `publish` job, which attaches every file to the draft),
after it has added two `cosign sign-blob` bundles, which no manifest lists because each is made after it:
`manifest.json.bundle`, the manifest's own signature, which `veyqctl` verifies before it trusts any sha256 or digest
the manifest names (from GitHub, a mirror or a directory alike), and `veyqctl.bundle`, which vouches for `veyqctl`
where no manifest has been checked yet: the operator's first fetch by hand. A release produced here and never
published carries neither, and `veyqctl` installs it only `--unsigned-local`.

**The desktop apps' files are not assets** (ADR 0139 decisions 8 and 12). `--app-file` copies a file beside the assets
and lists it by sha256 under the manifest's `apps`, never under `assets`: `veyqctl` downloads every asset into an
instance and the lanes attest the asset set, and an app package is neither the recipe nor installed by a lane, so it
changes neither (`asset_set_digest` reads `assets` alone). The publish gives each app file a `<name>.bundle` of its own
(`cosign sign-blob`), so a name is refused that an asset, a reserved name or another app file's bundle already takes,
as is one GitHub would rename. A release with no app file has no `apps` key at all.

**The images are named by digest.** A reference with a registry path (`/`) must carry `@sha256:<64 hex>`; only a
local build's bare `name:tag` may go without one, which is what `veyqctl --unsigned-local` accepts and nothing
else does. `--unscheduled` marks a major release that was not scheduled (cr-release-notices reads it), and is
refused on a release that does not change the major: an earlier `v<major>.*` in the git tags or in `<out>`.

Its limit: an absolute host path (`/srv/…`, `~/…`) in the compose file is the host's, unchecked and not
carried. A file the compose file does not name (Compose's own implicit `.env`, an override the operator adds)
is not part of the recipe, by construction.
"""
from __future__ import annotations  # `str | None` below — the repo's scripts run on Python 3.9

import argparse
import datetime
import hashlib
import json
import pathlib
import re
import shutil
import subprocess
import sys

try:
    import yaml
except ModuleNotFoundError:  # pragma: no cover - the recipe's derivation refuses without it (recipe_reads)
    yaml = None  # tree_release needs no YAML: the app packages' build counts the version where PyYAML is absent

import repo_layout  # noqa: E402 - where the deployment files and the test harnesses live (ADR 0106)

ROOT = pathlib.Path(__file__).resolve().parent.parent
COMPOSE = repo_layout.PROD_COMPOSE
ENV_TEMPLATE = repo_layout.ENV_TEMPLATE
# The template's asset name. GitHub renames a release asset whose name starts or ends with a period (its REST docs,
# "Upload a release asset"), so `.env.example` would be published under another name than the manifest lists and every
# `veyqctl install` from GitHub would miss it. The compose file never reads the template, so its asset drops the dot.
TEMPLATE_ASSET = "env.example"
# The tools that operate a release, by asset name: `veyqctl` itself, and the backup tool its `backup`, `restore` and
# `upgrade` import from the running release's directory (shipped beside it rather than folded in: cr-veyqctl).
TOOLS = {"veyqctl": repo_layout.VEYQCTL, "instance_backup.py": repo_layout.INSTANCE_BACKUP}
# `veyqctl` knows the release it was published as (ADR 0096 decision 9): its one `RELEASE` line, None in the tree, names
# the release in the copy a release carries ([stamp_veyqctl]). The manifest's sha256 and `veyqctl.bundle` are of that
# copy, and a promotion that produces the set again from the same commit stamps the same bytes (ADR 0091 decision 5).
VEYQCTL_UNSTAMPED = re.compile(r"(?m)^RELEASE: str \| None = None$")
MANIFEST = "manifest.json"
RELEASES = "releases.json"
# `veyqctl`'s keyless signature, written by the publish (`cosign sign-blob --bundle`) beside the assets this file
# produces and uploaded with them: the operator checks the `veyqctl` they fetched by hand against it before it runs
# (ADR 0096 decision 3). It is not in the manifest — it is made after it, and it is what vouches for `veyqctl` where
# no manifest has been checked yet. Named here so no recipe file can take its name.
VEYQCTL_BUNDLE = "veyqctl.bundle"
# The manifest's keyless signature, written by the publish (`cosign sign-blob --bundle`) after this file wrote the
# manifest and uploaded beside it: `veyqctl` verifies it against the images' identity before it trusts any sha256 or
# digest the manifest names (inbox #469, ADR 0057 §3). Named here so no recipe file can take its name, and
# validate_release_identity.py holds the publish's `--bundle` and `veyqctl`'s `MANIFEST_BUNDLE_ASSET` to it.
MANIFEST_BUNDLE = "manifest.json.bundle"
# A name GitHub publishes as given: no leading or trailing period, nothing but letters, digits, `.`, `_` and `-`.
ASSET_NAME = re.compile(r"^[A-Za-z0-9_-](?:[A-Za-z0-9._-]*[A-Za-z0-9_-])?$")

DIGEST_REF = re.compile(r"^[^\s@]+@sha256:[0-9a-f]{64}$")
LOCAL_REF = re.compile(r"^[a-z0-9][a-z0-9._-]*(?::[A-Za-z0-9._-]+)?$")
TAG = re.compile(r"^v([0-9]+)\.([0-9]+)$")


class ReleaseError(Exception):
    """A refusal: the message is the whole explanation, printed as is."""


# ---- the recipe set ----------------------------------------------------------------------------------------

def _short_volume_source(spec: str) -> str | None:
    """The source half of a short-syntax volume, or None for an anonymous one. A `:` inside `${…}` is not a split."""
    depth = 0
    for i, ch in enumerate(spec):
        if spec.startswith("${", i):
            depth += 1
        elif ch == "}" and depth:
            depth -= 1
        elif ch == ":" and not depth:
            return spec[:i]
    return None


def recipe_reads(compose: pathlib.Path = COMPOSE) -> tuple[dict[str, list[str]], list[str]]:
    """Every file `compose` reads relative to itself, by asset name, with where it reads it; and the refusals.

    A path is RELATIVE when Compose resolves it against the file's directory: a short-syntax volume source that
    starts with `.`, and any non-absolute bind source, env file, label file, config or secret file. An absolute
    or `~` path is the host's (the limit); a short-syntax source that starts with neither is a named volume.
    """
    reads: dict[str, list[str]] = {}
    errors: list[str] = []
    name = compose.name
    if yaml is None:
        print("PyYAML is required (pip install pyyaml)", file=sys.stderr)
        sys.exit(2)
    try:
        doc = yaml.safe_load(compose.read_text()) or {}
    except (OSError, yaml.YAMLError) as e:
        return reads, [f"{name} cannot be read as YAML ({e}), so nothing it reads can be derived"]
    if not isinstance(doc, dict):
        return reads, [f"{name} is not a mapping, so nothing it reads can be derived"]

    if "include" in doc:
        errors.append(
            f"{name} has a top-level `include:` — the included files read paths relative to THEMSELVES and can "
            f"include again, so the set of files the recipe reads would no longer be this file's to derive. The "
            f"recipe is one file; inline what it includes."
        )

    def path(raw: object, where: str, *, short_volume: bool = False) -> None:
        if not isinstance(raw, str) or not raw:
            return
        if "${" in raw or re.search(r"\$[A-Za-z_]", raw):
            errors.append(
                f"{name} {where} reads `{raw}`, a path with a variable in it — which file the stack reads would "
                f"then be the operator's environment's to say, and a release cannot carry a file it cannot name"
            )
            return
        if raw.startswith(("/", "~")):
            return  # the host's: the limit
        if short_volume and not raw.startswith("."):
            return  # a named volume
        parts = pathlib.PurePosixPath(raw).parts
        if ".." in parts:
            errors.append(
                f"{name} {where} reads `{raw}`, outside the directory the recipe is installed into — a release "
                f"carries the files beside the compose file and nothing above it"
            )
            return
        rel = [p for p in parts if p != "."]
        if len(rel) != 1:
            errors.append(
                f"{name} {where} reads `{raw}`, a path with a directory in it — a release asset is a flat name "
                f"(a GitHub Release has no directories), so the recipe reads only files beside it"
            )
            return
        asset = rel[0]
        if not ASSET_NAME.match(asset):
            errors.append(
                f"{name} {where} reads `{raw}`, a name a GitHub Release does not publish as given (it renames a "
                f"leading or trailing period and any character but letters, digits, `.`, `_` and `-`), so the "
                f"release would carry it under a name the recipe does not read — rename the file"
            )
            return
        if not (compose.parent / asset).is_file():
            errors.append(
                f"{name} {where} reads `{raw}`, which is not a file beside it in the tree — the release would carry "
                f"a recipe that reads a file it does not have"
            )
            return
        reads.setdefault(asset, []).append(where)

    services = doc.get("services") or {}
    for svc, body in services.items() if isinstance(services, dict) else []:
        if not isinstance(body, dict):
            continue
        if "extends" in body:
            errors.append(
                f"{name} services.{svc} uses `extends` — it pulls a service in from another file, whose paths "
                f"resolve against THAT file; the recipe is one file, so write the service out"
            )
        for i, vol in enumerate(body.get("volumes") or []):
            where = f"services.{svc}.volumes[{i}]"
            if isinstance(vol, str):
                path(_short_volume_source(vol), where, short_volume=True)
            elif isinstance(vol, dict) and vol.get("type") == "bind":
                path(vol.get("source"), f"{where} (long-form bind)")
        for key in ("env_file", "label_file"):
            value = body.get(key)
            for i, item in enumerate(value if isinstance(value, list) else [value] if value else []):
                raw = item.get("path") if isinstance(item, dict) else item
                path(raw, f"services.{svc}.{key}" + (f"[{i}]" if isinstance(value, list) else ""))
    for section in ("configs", "secrets"):
        block = doc.get(section) or {}
        for key, body in block.items() if isinstance(block, dict) else []:
            if isinstance(body, dict) and "file" in body:
                path(body["file"], f"{section}.{key}.file")

    fixed = {COMPOSE.name, TEMPLATE_ASSET, MANIFEST, VEYQCTL_BUNDLE, MANIFEST_BUNDLE, *TOOLS}
    for asset in sorted(set(reads) & fixed):
        if asset != COMPOSE.name:
            errors.append(f"{name} reads a file named `{asset}`, which is also the name of a release asset of its own")
    return reads, errors


def recipe_set() -> dict[str, pathlib.Path]:
    """The recipe, by asset name: the compose file, the `.env` template (as `TEMPLATE_ASSET`), and every file the
    compose file reads."""
    reads, errors = recipe_reads()
    if errors:
        raise ReleaseError("the recipe set cannot be derived:\n  - " + "\n  - ".join(errors))
    files = {COMPOSE.name: COMPOSE, TEMPLATE_ASSET: ENV_TEMPLATE}
    for asset in sorted(reads):
        files[asset] = COMPOSE.parent / asset
    for asset, source in files.items():
        if not source.is_file():
            raise ReleaseError(f"`{source.relative_to(ROOT)}` does not exist, so no release can carry `{asset}`")
    return files


def stamp_veyqctl(text: str, release: str) -> str:
    """`veyqctl`'s source with its `RELEASE` line naming `release`: the copy a release carries."""
    found = len(VEYQCTL_UNSTAMPED.findall(text))
    if found != 1:
        raise ReleaseError(
            f"`veyqctl` has {found} lines `RELEASE: str | None = None`, not one — the tree's copy names no release, and "
            f"that one line is where a release writes its own"
        )
    return VEYQCTL_UNSTAMPED.sub(f'RELEASE: str | None = "{release}"', text)


def write_assets(dest: pathlib.Path, release: str) -> list[str]:
    """Copy the recipe set and the tools into `dest` (which must exist), `veyqctl` stamped with `release`, and return
    the asset names written."""
    files = dict(recipe_set())
    for asset, source in TOOLS.items():
        if not source.is_file():
            raise ReleaseError(f"`{source.relative_to(ROOT)}` does not exist, so no release can carry `{asset}`")
        files[asset] = source
    for asset in files:
        if not ASSET_NAME.match(asset):
            raise ReleaseError(f"`{asset}` is not a name a GitHub Release publishes as given, so no release can carry it")
    for asset, source in files.items():
        if asset == "veyqctl":
            (dest / asset).write_text(stamp_veyqctl(source.read_text(), release))
        else:
            shutil.copyfile(source, dest / asset)
    return sorted(files)


# ---- the release the tree names ----------------------------------------------------------------------------

def _git(root: pathlib.Path, *args: str) -> str:
    proc = subprocess.run(["git", *args], cwd=root, capture_output=True, text=True)
    if proc.returncode != 0:
        raise ReleaseError(f"git {' '.join(args)} failed: {proc.stderr.strip()}")
    return proc.stdout.strip()


def tree_release(root: pathlib.Path = ROOT, commit: str = "HEAD") -> str:
    """`<major>.<minor>` exactly as `checks.yml`'s `veyq-version` step counts it (ADR 0057 §1), of `commit`: the
    checkout's HEAD unless one is named (Publish counts the tested ancestor of a docs-only HEAD, `snapshot.py
    checks-run`).

    That step is the authority; validate_release_identity.py runs both against one throwaway history and holds
    them to the same answer, so this copy cannot drift from it unnoticed.
    """
    if commit == "HEAD":
        major = (root / "VERSION").read_text().strip() if (root / "VERSION").is_file() else ""
    else:
        major = _git(root, "show", f"{commit}:VERSION").strip()
    if not re.fullmatch(r"[0-9]+", major):
        raise ReleaseError(f"VERSION must contain the major alone (the minor is counted from the history), got: {major!r}")
    if _git(root, "rev-parse", "--is-shallow-repository") != "false":
        raise ReleaseError("shallow checkout: the minor counts commits since VERSION last changed and needs the full history")
    base = _git(root, "log", "-1", "--format=%H", commit, "--", "VERSION")
    if not base:
        raise ReleaseError("no commit touches VERSION, so there is no point to count the minor from")
    return f"{major}.{_git(root, 'rev-list', '--count', f'{base}..{commit}')}"


def check_image(role: str, ref: str) -> None:
    if DIGEST_REF.match(ref) or LOCAL_REF.match(ref):
        return
    raise ReleaseError(
        f"--{role} `{ref}` names a registry image without a digest. A release is deployed by the digests its manifest "
        f"names (ADR 0057); only a local build's bare `name:tag` goes without one, for `veyqctl --unsigned-local`."
    )


def earlier_releases_of_major(out: pathlib.Path, major: int, minor: int) -> list[str]:
    tags = _git(ROOT, "tag", "--list", f"v{major}.*").split()
    try:
        listed = json.loads((out / RELEASES).read_text()).get("releases", [])
    except FileNotFoundError:
        listed = []
    tags += [str(r.get("tag")) for r in listed if isinstance(r, dict)]
    earlier = set()
    for tag in tags:
        m = TAG.match(tag)
        if m and int(m.group(1)) == major and int(m.group(2)) < minor:
            earlier.add(tag)
    return sorted(earlier)


def major_entry(release: str) -> str | None:
    """The release a new major is entered from, which the `veyq-tools` image bakes (ADR 0098, its gate's entry rule):
    `run_web_e2e.major_entry_ref()` for RELEASE's major — the newest release of the previous major among every tag of
    the repository, a `release/<old>.x` branch's fix releases included (ADR 0085 decision 10). That is the ONE
    derivation lane L2's major-entry leg, lane L3's selection and the chart check's `--upgrade-major-entry` prove from,
    so the gate never admits an entry the pipeline did not prove. None for major 0, where the previous major has no
    release tag, and while the pin file says `release: none`. The manifest carries the same answer as `majorEntry`,
    which `veyqctl` routes by, so a Compose instance and a cluster cross into a major from the one release that was
    proved; the promotion holds the baked one to the one the tags name then (`promote.py`, check 8)."""
    sys.path.insert(0, str(ROOT / "scripts"))
    import run_web_e2e  # noqa: E402 — the lanes' own derivation, imported only for this question

    ours = re.match(r"^([0-9]+)\.", release)
    if not ours:
        raise ReleaseError(f"`{release}` is not a release number (`<major>.<minor>`)")
    tag = run_web_e2e.major_entry_ref(int(ours.group(1)))
    found = TAG.match(tag) if tag else None
    return f"{found.group(1)}.{found.group(2)}" if found else None


def check_app_files(files: list[pathlib.Path], assets: list[str]) -> dict[str, pathlib.Path]:
    """The app files by name, refused where a name is no file, is not one GitHub publishes as given, or would take
    (with its `.bundle`) the name of an asset, a reserved file or another app file."""
    taken = set(assets) | {MANIFEST, RELEASES, VEYQCTL_BUNDLE, MANIFEST_BUNDLE}
    by_name: dict[str, pathlib.Path] = {}
    for path in files:
        name = path.name
        if not path.is_file():
            raise ReleaseError(f"--app-file `{path}` is not a file")
        if not ASSET_NAME.match(name):
            raise ReleaseError(f"--app-file `{name}` is not a name a GitHub Release publishes as given")
        for own in (name, f"{name}.bundle"):
            if own in taken or own in by_name or any(own == f"{n}.bundle" for n in by_name):
                raise ReleaseError(f"--app-file `{name}` would publish `{own}`, a name the release already carries — "
                                   f"an app file is listed under `apps`, never in an asset's or a bundle's place")
        by_name[name] = path
    return by_name


def produce(out: pathlib.Path, app: str, admin: str, unscheduled: bool, tools: str | None = None, *,
            release: str | None = None, app_files: list[pathlib.Path] | None = None) -> pathlib.Path:
    """Produce one release into `out`: the tree's, or — `release` — another one by name, which only the stack lane's
    stub mirror asks for (`scripts/run_stack_e2e.py`: a release newer than the one its instance is stamped with, in the
    layout the instance's release check reads, ADR 0090 decision 1). The command line has no way to pass it, so the
    publish only ever produces the release its tree names."""
    check_image("app", app)
    check_image("admin", admin)
    if tools is not None:
        check_image("tools", tools)
    if release is None:
        release = tree_release()
    elif not TAG.match(f"v{release}"):
        raise ReleaseError(f"`{release}` is not a release number (`<major>.<minor>`)")
    tag = f"v{release}"
    major, minor = (int(x) for x in release.split("."))
    out.mkdir(parents=True, exist_ok=True)
    if unscheduled and (earlier := earlier_releases_of_major(out, major, minor)):
        raise ReleaseError(
            f"--unscheduled marks a release that changes the major, and {tag} does not: {', '.join(earlier)} "
            f"already released major {major}"
        )
    dest = out / tag
    if dest.exists():
        raise ReleaseError(f"{dest} already exists — a release is immutable; remove it to produce {tag} again")
    date = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
    dest.mkdir()
    try:
        written = write_assets(dest, release)
        apps = check_app_files(app_files or [], written)
        for name, source in apps.items():
            shutil.copyfile(source, dest / name)
        # The asset list is what `veyqctl` downloads — from any source alike, and an HTTP mirror cannot be listed —
        # and each sha256 is what it checks a downloaded file against before it lands in `releases/<release>/`.
        assets = {name: hashlib.sha256((dest / name).read_bytes()).hexdigest() for name in written}
        # `tools` is the image a cluster's backup gate and restore Job run (ADR 0098); `veyqctl` reads `app` and `admin`
        # only, since Compose never runs it. The manifest is signed as one file, so the key is bound like the others.
        images = {"app": app, "admin": admin, **({"tools": tools} if tools is not None else {})}
        # `majorEntry` is the release this one's major is entered from, the one its lanes L2 and L3 ran from and its
        # tools image bakes ([major_entry]): `veyqctl` crosses into this release only from it (ADR 0096 decision 5).
        manifest = {"release": release, "date": date, "images": images, "unscheduled": unscheduled,
                    "majorEntry": major_entry(release), "assets": assets}
        if apps:
            # what a person checks a downloaded app file against once the manifest verified (ADR 0139 decision 8)
            manifest["apps"] = {name: hashlib.sha256((dest / name).read_bytes()).hexdigest() for name in sorted(apps)}
        (dest / MANIFEST).write_text(json.dumps(manifest, indent=2) + "\n")
    except BaseException:
        shutil.rmtree(dest, ignore_errors=True)
        raise
    index = out / RELEASES
    releases = json.loads(index.read_text()).get("releases", []) if index.is_file() else []
    releases = [r for r in releases if r.get("tag") != tag]
    releases.append({"tag": tag, "date": date, "prerelease": False, "manifest": f"{tag}/{MANIFEST}"})
    releases.sort(key=lambda r: tuple(int(x) for x in TAG.match(r["tag"]).groups()) if TAG.match(r["tag"]) else (-1, -1))
    index.write_text(json.dumps({"releases": releases}, indent=2) + "\n")
    return dest


def asset_set_digest(dest: pathlib.Path) -> str:
    """`sha256:<hex>` of the asset set a produced release `dest` (`<out>/<tag>/`) carries: the manifest's `assets` map —
    every asset by name and sha256 — as canonical JSON (sorted keys, no whitespace), after checking each file against it.

    Lane L1 records it in its attestation for the set it installed, and a promotion produces the set again from the
    same commit and refuses another hash (ADR 0091 decision 5). Deliberately NOT the manifest's bytes: its `date`, its
    image references (the lane's local `name:tag`, a release's `tag@digest` — the images are attested by digest on
    their own) and `unscheduled` (a promotion's input) differ between two productions of one commit; everything a lane
    installs from the set is in the map."""
    try:
        assets = json.loads((dest / MANIFEST).read_text()).get("assets")
    except (OSError, ValueError) as e:
        raise ReleaseError(f"{dest / MANIFEST} cannot be read ({e}), so the asset set has no hash")
    if not isinstance(assets, dict) or not assets:
        raise ReleaseError(f"{dest / MANIFEST} lists no assets, so the asset set has no hash")
    for name, want in sorted(assets.items()):
        path = dest / name
        if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != want:
            raise ReleaseError(f"{path} is missing or is not the file the manifest lists, so the set is not the produced one")
    canonical = json.dumps(assets, sort_keys=True, separators=(",", ":")).encode()
    return f"sha256:{hashlib.sha256(canonical).hexdigest()}"


def main() -> int:
    parser = argparse.ArgumentParser(description="Produce one veyq release as files, in the mirror layout.")
    parser.add_argument("out", type=pathlib.Path, nargs="?",
                        help="the mirror directory; the release lands in <out>/<tag>/")
    parser.add_argument("--app", help="the app image, by digest (or a local build's name:tag)")
    parser.add_argument("--admin", help="the admin image, by digest (or a local build's name:tag)")
    parser.add_argument("--tools", default=None,
                        help="the tools image (ADR 0098), by digest (or a local build's name:tag); manifest images.tools")
    parser.add_argument("--unscheduled", action="store_true", help="mark an unscheduled major release")
    parser.add_argument("--app-file", action="append", default=[], type=pathlib.Path, metavar="FILE",
                        help="a desktop app's package or the MSIX's certificate, listed under the manifest's `apps` "
                             "(ADR 0139); repeatable")
    parser.add_argument("--major-entry", metavar="RELEASE", default=None,
                        help="print the release the tools image of RELEASE bakes as its major entry (empty: none), "
                             "and write nothing")
    parser.add_argument("--asset-set", metavar="RELEASE_DIR", type=pathlib.Path, default=None,
                        help="print the asset-set hash of a produced release (<out>/<tag>/) and write nothing")
    args = parser.parse_args()
    if args.asset_set is not None:
        try:
            print(asset_set_digest(args.asset_set))
        except ReleaseError as e:
            print(f"release_assets: {e}", file=sys.stderr)
            return 1
        return 0
    if args.major_entry is not None:
        try:
            print(major_entry(args.major_entry) or "")
        except (ReleaseError, ValueError) as e:
            print(f"release_assets: {e}", file=sys.stderr)
            return 1
        return 0
    if args.out is None or not args.app or not args.admin:
        parser.error("<out>, --app and --admin are required to produce a release")
    try:
        dest = produce(args.out, args.app, args.admin, args.unscheduled, args.tools, app_files=args.app_file)
    except ReleaseError as e:
        print(f"release_assets: {e}", file=sys.stderr)
        return 1
    for asset in sorted(p.name for p in dest.iterdir()):
        print(dest / asset)
    print(f"{dest.name}: {len(list(dest.iterdir()))} asset(s); {args.out / RELEASES} lists it")
    return 0


if __name__ == "__main__":
    sys.exit(main())
