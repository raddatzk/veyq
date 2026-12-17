#!/usr/bin/env python3
"""LAN mode's tunnel: the one thing that makes the dev instance reachable from the home network, and only while it runs.

infra/README.md § LAN mode. The dev stack publishes every port on loopback (`validate_compose_posture.py` assertion 7:
its keys are public with the repository), LAN mode's door `traefik-lan` included (`127.0.0.1:18082`, its routes
narrowed to `/api/` and an object's reads and writes). This script listens on the network and hands each connection
to that door unchanged, byte for byte — the Host a device sent included, which the backend picks the tenant from and
the store checks a presigned URL's signature against. It filters nothing itself: what the network may reach is the
door's routes, never decided here.

It runs in the foreground and nowhere else: no daemon, no restart, nothing left behind. Ctrl+C closes the door; so does
closing the terminal or a reboot. It logs no connection (no reader's address is kept, as the production proxy keeps
none), only that it opened and closed.

Usage: lan_tunnel.py [--port 18081] [--door 18082]
  --port  where devices reach it, on every interface (the launcher's `veyq.lanPort`; the store signs for this port)
  --door  traefik-lan's loopback port (VEYQ_LAN_DOOR_PORT); the target is always 127.0.0.1, never another host
"""
from __future__ import annotations

import argparse
import asyncio
import socket
import subprocess
import sys

CHUNK = 64 * 1024


def bonjour_name() -> str | None:
    """The Mac's `.local` name, for the line it prints; None elsewhere."""
    try:
        out = subprocess.run(["scutil", "--get", "LocalHostName"], capture_output=True, text=True, timeout=5)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return f"{out.stdout.strip().lower()}.local" if out.returncode == 0 and out.stdout.strip() else None


async def pipe(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
    try:
        while data := await reader.read(CHUNK):
            writer.write(data)
            await writer.drain()
    except (ConnectionError, asyncio.CancelledError):
        pass
    finally:
        try:
            writer.close()
        except Exception:  # the peer may be gone already
            pass


async def main(port: int, door: int) -> int:
    try:  # the door must be up, or every device would meet a closed connection with no reason given
        _, probe = await asyncio.wait_for(asyncio.open_connection("127.0.0.1", door), 3)
        probe.close()
    except (OSError, asyncio.TimeoutError):
        print(f"lan_tunnel: nothing answers on 127.0.0.1:{door} — start the door first "
              f"(./gradlew infra:up with veyq.lanHost set, infra/README.md § LAN mode)", file=sys.stderr)
        return 1

    async def handle(client_reader: asyncio.StreamReader, client_writer: asyncio.StreamWriter) -> None:
        try:
            door_reader, door_writer = await asyncio.open_connection("127.0.0.1", door)
        except OSError:
            client_writer.close()
            return
        await asyncio.gather(pipe(client_reader, door_writer), pipe(door_reader, client_writer))

    server = await asyncio.start_server(handle, host=None, port=port, family=socket.AF_UNSPEC, reuse_address=True)
    name = bonjour_name()
    print(f"lan_tunnel: the door is open on port {port}{f' — http://{name}:{port}' if name else ''} → 127.0.0.1:{door}. "
          f"Ctrl+C closes it.", flush=True)
    async with server:
        try:
            await server.serve_forever()
        except asyncio.CancelledError:
            pass
    return 0


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    args.add_argument("--port", type=int, default=18081)
    args.add_argument("--door", type=int, default=18082)
    a = args.parse_args()
    try:
        code = asyncio.run(main(a.port, a.door))
    except KeyboardInterrupt:
        code = 0
    print("lan_tunnel: the door is closed.", flush=True)
    sys.exit(code)
