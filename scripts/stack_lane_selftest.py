#!/usr/bin/env python3
"""Self-test of what the stack lanes do about the host's ports (scripts/stack_lane.py), offline and Docker-free.

  1. **the overlay publishes the recipe's ports on loopback** — every entry of the recipe's Traefik, the same host and
     container port, on 127.0.0.1, under `!override`: a port the recipe gains or moves is red here, since the overlay's
     list replaces the recipe's and would hide it from every lane;
  2. **no reading of the overlay loses that** — lane L2's override file (L3's and the archive's too), the volume
     measurement's and the profile's, each read back: a list that lost its tag is merged into the recipe's, and the run
     binds every address again;
  3. **a taken port names its holder** — a real listener: `ports_free` refuses and names this process; on Linux, where
     all of 127.0.0.0/8 is local, a listener on 127.0.0.2 alone leaves `ports_free` green (the run does not bind there)
     and the run's bind of 127.0.0.1 free, and `port_holders` names it: the hosted runner's case
     (actions/runner-images#15496). That it refuses a bind of every address is the kernel's doing, recorded in the
     overlay and not bound here: CodeQL flags a wildcard bind, and it would test none of this repository's code.

What it cannot see: Compose and Docker, which read the tag and publish the ports — the lanes' run. `checks.yml`'s
`guards` job runs it:

    python3 scripts/stack_lane_selftest.py
"""
from __future__ import annotations

import os
import pathlib
import socket
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import compose_yaml  # noqa: E402
import measure_volume  # noqa: E402
import profile_hot_paths  # noqa: E402
import repo_layout  # noqa: E402
import run_stack_upgrade as l2  # noqa: E402
import stack_lane as lane  # noqa: E402

failures: list[str] = []


def check(label: str, ok: bool, detail: str = "") -> None:
    print(f"{'ok  ' if ok else 'FAIL'} {label}{(' — ' + detail) if detail and not ok else ''}")
    if not ok:
        failures.append(label)


def traefik_ports(path: pathlib.Path) -> list:
    return compose_yaml.load(path.read_text(encoding="utf-8"))["services"][lane.TRAEFIK_SERVICE].get("ports", [])


def overlay_cases() -> None:
    wanted = [f"127.0.0.1:{port}" for port in traefik_ports(repo_layout.PROD_COMPOSE)]
    check("the recipe's Traefik publishes a port at all", bool(wanted))

    def holds(label: str, path: pathlib.Path) -> None:
        ports = traefik_ports(path)
        check(f"{label}: the recipe's ports, on loopback, replacing the recipe's",
              isinstance(ports, compose_yaml.Override) and list(ports) == wanted,
              f"{type(ports).__name__} {ports}, not {compose_yaml.OVERRIDE} {wanted}")

    holds("the overlay", lane.OVERLAY)
    with tempfile.TemporaryDirectory(prefix="stack_lane_selftest_") as tmp:
        out = pathlib.Path(tmp)
        holds("lane L2's override file", l2.override(out))
        measure_volume.measurement_overlay(lane.OVERLAY, out / "volume.yml", "0,1", "2,3")
        holds("the volume measurement's", out / "volume.yml")
        profile_hot_paths.profile_overlay(lane.OVERLAY, out / "profile.yml", out, "canary")
        holds("the profile's", out / "profile.yml")


def listener(address: str) -> socket.socket:
    held = socket.socket()
    held.bind((address, 0))
    held.listen()
    return held


def binds_loopback(port: int) -> bool:
    with socket.socket() as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)  # as Docker binds
        try:
            s.bind(("127.0.0.1", port))
        except OSError:
            return False
    return True


def refusal() -> str:
    try:
        lane.ports_free()
    except lane.Red as error:
        return str(error)
    return ""


def holder_cases() -> None:
    me = str(os.getpid())
    with listener("127.0.0.1") as held:
        port = held.getsockname()[1]
        lane.HOST_PORTS = (port,)
        said = refusal()
        check("a port taken on 127.0.0.1 is refused, its holder named", str(port) in said and me in said, said or "green")
    check("a free port is not refused", refusal() == "", refusal())
    if sys.platform != "linux":
        print("skip the 127.0.0.2 cases: only Linux has all of 127.0.0.0/8 local (the CI job runs them)")
        return
    with listener("127.0.0.2") as held:
        port = held.getsockname()[1]
        lane.HOST_PORTS = (port,)
        check("a listener on 127.0.0.2 alone does not refuse the run", refusal() == "", refusal())
        check("it allows the bind the run makes", binds_loopback(port))
        said = lane.port_holders()
        check("the holder on 127.0.0.2 is named", f"127.0.0.2:{port}" in said and me in said, said)


def main() -> int:
    overlay_cases()
    holder_cases()
    print(f"\nstack lane self-test: {'RED — ' + str(len(failures)) + ' failed' if failures else 'OK'}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
