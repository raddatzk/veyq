"""Where the code surfaces, the deployment files and the test harnesses live — the one place a script learns it
(ADR 0106).

Every script that reads a code surface (the backend, the web client, the admin surface, the crypto package), the app
image's Dockerfile, a Compose file, the `.env` template, the Helm chart, the tools image's Dockerfile, the browser
suite, lane L1's overlay or the API fuzzer asks this module instead of spelling the path itself. A path split over
`/` (`ROOT / "infra" / "fuzz"`) is exactly what a grep for the joined path misses, which is why none is spelled
outside this file (cr-repo-layout-infra-and-tests).

Two kinds of reader keep their own literal on purpose, each saying so where it does:
- `instance_backup.py` (and its selftest) ship alone — into the tools image's `/opt/veyq/` and as a release asset —
  where this module is not beside them; the selftest compares their defaults with this module when it runs in the
  repository.
- `validate_guard_gaps.py`'s forgeries, where a forgery must spell the path it forges.

Not a guard (no `validate_` prefix): it asserts nothing and is imported by the scripts that use it.
"""
from __future__ import annotations

import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent

# The code surfaces (ADR 0106 decision 5), under `src/` since stage 2. Not to be confused with a surface's own `src/`
# (`src/web/src`, a Gradle module's `src/main`), which is the surface's business.
SRC = ROOT / "src"
BACKEND = SRC / "backend"
WEB = SRC / "web"
ADMIN_WEB = SRC / "admin-web"
CRYPTO = SRC / "packages/crypto"
# The Kotlin core compiled for JavaScript (ADR 0155 decision 6): its `dist/` is Gradle's `:composition:jsPackage` output. Not in
# `SURFACES`: no release ships it yet.
CORE_JS = SRC / "packages/core-js"
# The veyq app (ADR 0123): a Gradle build of its own, with the Android app's sources and the Apple app's. Not in
# `SURFACES`: no release ships it yet, and no predecessor's tree is read for it.
MOBILE = SRC / "mobile"
MOBILE_ANDROID = MOBILE / "android"
MOBILE_APPLE = MOBILE / "apple"
# The Kotlin core's modules (ADR 0155 decision 7.1): the platform, one module per application below `apps/`, the
# composition every client links, the test support the modules' tests share; the build's includes name them
# (`MOBILE_SETTINGS`, read by `mobile_core_modules`), scripts/validate_mobile_module_graph.py holds them to it.
MOBILE_CORE = MOBILE / "core"
MOBILE_APPS = MOBILE / "apps"
MOBILE_COMPOSITION = MOBILE / "composition"
MOBILE_TESTING = MOBILE / "testing"
MOBILE_SETTINGS = MOBILE / "settings.gradle.kts"
# The Linux app (ADR 0123's Consequences, the Linux app): a Cargo package, built and run in a container by its `run.py`.
MOBILE_LINUX = MOBILE / "linux"
# The Windows app (ADR 0161 decision 5): driven on a Windows host from this one by its `run.py`.
MOBILE_WINDOWS = MOBILE / "windows"
# The desktop packages' outward identity (ADR 0139 decision 12): the Flatpak's app id and the MSIX's Publisher.
DESKTOP_IDENTITY = MOBILE / "desktop-identity.json"
# The public half of the certificate that signs a released MSIX (ADR 0139 decisions 7 and 12): the tree's pin of the
# signer, committed by its owner when the certificate is made — never its key. scripts/msix_sign.py signs only as it.
MSIX_CERTIFICATE = MOBILE_WINDOWS / "veyq.cer"
# The public half of the release key that signs a released APK (ADR 0164 decisions 2 and 5): the tree's pin of the
# signer, committed by its owner when the key is made — never the key. scripts/apk_sign.py signs only as it.
APK_CERTIFICATE = MOBILE_ANDROID / "release-signer.der"
# The Windows build's central NuGet pins: Microsoft.Windows.SDK.BuildTools, whose signtool signs the release's MSIX.
WINDOWS_PACKAGES_PROPS = MOBILE_WINDOWS / "Directory.Packages.props"
# The web client's WebP encoder (ADR 0127): libwebp built by us, in a directory of its own inside the surface that ships it.
WEBP_ENCODER = WEB / "webp-encoder"
# Every surface, for the guards that iterate them.
SURFACES = (BACKEND, WEB, ADMIN_WEB, CRYPTO)
# Where a tree from before stage 2 carries each surface (repository-relative): a predecessor's tree (lane L2's and the
# archive's start tree, the local upgrade proof's build, `run_web_e2e.prepare_predecessor`)
# that may be of either layout (ADR 0106 decision 7). Never read for this checkout - only for another tree.
LEGACY_SURFACES = {BACKEND: "backend", WEB: "web", ADMIN_WEB: "admin-web", CRYPTO: "packages/crypto"}
# The two operator tools a release ships as assets, with their selftests (ADR 0106 decision 8). Not a surface: no
# reader takes them from a predecessor's tree, so they need no legacy path.
TOOLS_DIR = SRC / "tools"
VEYQCTL = TOOLS_DIR / "veyqctl.py"
INSTANCE_BACKUP = TOOLS_DIR / "instance_backup.py"

# A released image's Dockerfile lives beside the code it ships (ADR 0106 decision 9), and every one is built from the
# repository root (`docker build -f src/backend/Dockerfile .`). The app image is the backend's — the web's SPA is baked
# into its resources —; the tools image (ADR 0098), which only the chart runs, packages `instance_backup.py`.
APP_DOCKERFILE = BACKEND / "Dockerfile"
TOOLS_DOCKERFILE = TOOLS_DIR / "Dockerfile"

INFRA_DIR = ROOT / "infra"
# What Docker builds and Compose runs. The dev file declares its project name (`infra`), so the directory's name is
# not the project's (ADR 0106 decision 2).
DOCKER_DIR = INFRA_DIR / "docker"
DEV_COMPOSE = DOCKER_DIR / "docker-compose.yml"
PROD_COMPOSE = DOCKER_DIR / "docker-compose.prod.yml"
# The Compose files a guard over "every compose file" reads - named, never globbed: lane L1's overlay is not one of
# them, and a directory scan's reach would change whenever a file moved in or out of it.
COMPOSE_FILES = (DEV_COMPOSE, PROD_COMPOSE)
# Beside the file that reads `.env`: Compose reads `.env` from the project directory.
ENV_TEMPLATE = DOCKER_DIR / ".env.example"
# Where `instance_backup.py capture` writes by default (gitignored).
BACKUP_ROOT = INFRA_DIR / "backups"

# The Helm chart.
KUBERNETES_DIR = INFRA_DIR / "kubernetes"
CHART_DIR = KUBERNETES_DIR / "charts/veyq"
# Where a release before ADR 0106 carries its chart: `chart_upgrade_check.py` reads a predecessor's tree, which may
# be of either layout (ADR 0106 decision 3).
LEGACY_CHART_PATH = "charts/veyq"

# The test harnesses: the browser suite (the pnpm workspace member `@veyq/e2e`), lane L1's Compose overlay, the API fuzzer.
TESTS_DIR = ROOT / "tests"
E2E_DIR = TESTS_DIR / "e2e"
E2E_STACK_DIR = E2E_DIR / "stack"
FUZZ_DIR = TESTS_DIR / "fuzz"


def rel(path: pathlib.Path) -> str:
    """`path` relative to the repository root, `/`-separated — the form git, a workflow and a message spell."""
    return path.relative_to(ROOT).as_posix()


CHART_PATH = rel(CHART_DIR)


def tools_importable() -> None:
    """Put `TOOLS_DIR` on `sys.path`, so a script here can `import instance_backup` or `import veyqctl`: Python puts
    only the running script's own directory there, and the tools live in another one."""
    if str(TOOLS_DIR) not in sys.path:
        sys.path.insert(0, str(TOOLS_DIR))


def surface_paths(surface: pathlib.Path) -> tuple[str, str]:
    """(`surface` in this layout, in the layout before stage 2) - repository-relative, the forms `git ls-tree` takes."""
    return rel(surface), LEGACY_SURFACES[surface]


def surface_in(tree: pathlib.Path, surface: pathlib.Path) -> pathlib.Path:
    """`surface` in another checkout `tree` - a predecessor's worktree - in this layout where that tree has it, else
    where a tree from before stage 2 carries it (ADR 0106 decision 7). A tree with neither gets the legacy path, which
    then fails loudly where it is read (no jar, no `package.json`)."""
    current, legacy = surface_paths(surface)
    return tree / current if (tree / current).is_dir() else tree / legacy


def mobile_projects() -> list[str]:
    """Every project src/mobile/settings.gradle.kts includes (`:core`, `:apps:memories`, …), in its order; read, never spelled."""
    import re
    text = re.sub(r"//[^\n]*", "", MOBILE_SETTINGS.read_text(encoding="utf-8"))
    return [p for call in re.findall(r"\binclude\s*\(([^)]*)\)", text) for p in re.findall(r'"(:[\w:-]+)"', call)]


def mobile_project_dir(project: str) -> pathlib.Path:
    """The directory of mobile project [project] (`:apps:depot` → src/mobile/apps/depot), as Gradle maps it by default."""
    return MOBILE.joinpath(*project.strip(":").split(":"))


def mobile_core_modules() -> list[tuple[str, pathlib.Path]]:
    """The core's Kotlin modules — the platform, the applications, the composition and the test support — as
    (project, directory), in the settings' order: every included project but the clients (`:bridge`, `:android`)."""
    return [(p, mobile_project_dir(p)) for p in mobile_projects()
            if p in (":core", ":composition", ":testing") or p.startswith(":apps:")]


def mobile_core_sources(kind: str = "Main") -> list[pathlib.Path]:
    """The Kotlin source roots (`src/<set><kind>/kotlin`) of every core module, `kind` "Main" or "Test" (a suffix of the
    set's name): what a guard over the core's code reads, wherever a file's module put it."""
    return sorted(s / "kotlin" for _, d in mobile_core_modules() for s in (d / "src").glob(f"*{kind}") if (s / "kotlin").is_dir())

