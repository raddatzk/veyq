#!/usr/bin/env python3
"""Launches the debug Apple app in a booted simulator, signed in as the seeded dev principal (the app's `?devlogin`).

Reads VEYQ_EMAIL, VEYQ_PASSWORD, VEYQ_SECRET_KEY and VEYQ_TENANT_DOMAIN from the repository's `.run/.env` (written by
`./gradlew backend:seed`; `VEYQ_ENV_FILE` names another, e.g. the main checkout's from a worktree) and hands them to the app as its environment through `simctl launch` (`SIMCTL_CHILD_…`);
nothing is printed. The simulator resolves the `*.localhost` tenant as the Mac does.

Usage: devlogin.py <device name or UDID> [port] [--remember] [--unlock] [--kit]   (default port 8080, the dev backend)
  --remember  answer the offer after the sign-in with the presence level (the simulator asks for Face ID)
  --unlock    hand only the password, for the unlock screen of a password-trusted account; it also fills "Manage
              servers"' password field once (the way back to the password trust), for the pass to press
  --kit       hand only the password, for a sign-in that holds an Emergency Kit: it waits for the kit the pass picks or
              scans (`VEYQ_DEV_KIT`, `VEYQ_DEV_KIT_SCAN` and `VEYQ_DEV_CAMERA` in this environment are passed on) and then
              signs in with the form's email and server and the kit's held Secret Key

VEYQ_DEV_SERVER in this environment is the server the sign-in uses instead of `<tenant domain>:<port>` — LAN mode's
tenant at its door (`http://<name>.local:18081`, infra/README.md § LAN mode), written with its scheme, since a bare host
other than `*.localhost` is https.
"""
from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
BUNDLE = "app.veyq"


def env() -> dict[str, str]:
    out: dict[str, str] = {}
    path = Path(os.environ["VEYQ_ENV_FILE"]) if os.environ.get("VEYQ_ENV_FILE") else ROOT / ".run/.env"
    for line in path.read_text().splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip().strip('"').strip("'")
    return out


def main() -> None:
    flags = {a for a in sys.argv[1:] if a.startswith("--")}
    positional = [a for a in sys.argv[1:] if not a.startswith("--")]
    if not positional:
        sys.exit(__doc__)
    device = positional[0]
    port = positional[1] if len(positional) > 1 else "8080"
    e = env()
    child = dict(os.environ)
    if "--unlock" in flags:
        child["SIMCTL_CHILD_VEYQ_DEV_UNLOCK_PASSWORD"] = e["VEYQ_PASSWORD"]
    elif "--kit" in flags:
        child["SIMCTL_CHILD_VEYQ_DEV_KIT_PASSWORD"] = e["VEYQ_PASSWORD"]
        for name in ("VEYQ_DEV_KIT", "VEYQ_DEV_KIT_SCAN", "VEYQ_DEV_CAMERA"):
            if os.environ.get(name):
                child[f"SIMCTL_CHILD_{name}"] = os.environ[name]
    else:
        child.update({
            "SIMCTL_CHILD_VEYQ_DEV_SERVER": os.environ.get("VEYQ_DEV_SERVER") or f"{e['VEYQ_TENANT_DOMAIN']}:{port}",
            "SIMCTL_CHILD_VEYQ_DEV_EMAIL": e["VEYQ_EMAIL"],
            "SIMCTL_CHILD_VEYQ_DEV_PASSWORD": e["VEYQ_PASSWORD"],
            "SIMCTL_CHILD_VEYQ_DEV_SECRET_KEY": e["VEYQ_SECRET_KEY"],
            "SIMCTL_CHILD_VEYQ_DEV_REMEMBER": "1" if "--remember" in flags else "0",
        })
    subprocess.run(["xcrun", "simctl", "terminate", device, BUNDLE], capture_output=True)
    r = subprocess.run(["xcrun", "simctl", "launch", device, BUNDLE], env=child, capture_output=True, text=True)
    print("devlogin: launched" if r.returncode == 0 else f"devlogin: simctl failed ({r.returncode}): {r.stderr.strip()[:200]}")


if __name__ == "__main__":
    main()
