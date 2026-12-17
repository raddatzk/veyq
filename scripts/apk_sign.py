#!/usr/bin/env python3
"""Sign an APK, and refuse anything but the staged entries under the expected signer (ADR 0164 decisions 2, 4 and 5).
`app-release.yml`'s `apk-sign` runs `sign` with the release key; Checks' `apk` job signs a copy with a throwaway key
through the same function (`src/mobile/android/package.py sign-copy`); `app_release.py` runs `certificate` before a
promotion writes anything and `compare` again over the signed copy before the manifest names it.

    python3 scripts/apk_sign.py certificate [--certificate <file>]          # the committed signer
    python3 scripts/apk_sign.py compare --unsigned <apk> --signed <apk> [--certificate <file>]
    python3 scripts/apk_sign.py tools                                       # the pinned build tools, installed if missing
    python3 scripts/apk_sign.py sign --apk <unsigned apk> --out <dir>       # the release key, from the environment

**The signer is pinned in the tree, its key is not.** `src/mobile/android/release-signer.der` (repo_layout.APK_CERTIFICATE)
is the public half of the release key, committed by its owner when the key is made (infra/README.md § Cutting a
release); the keystore and its passwords reach the signing job only as secrets of the GitHub environment
`android-signing` (VEYQ_APK_KEYSTORE_BASE64, VEYQ_APK_KEYSTORE_PASSWORD, VEYQ_APK_KEY_ALIAS, VEYQ_APK_KEY_PASSWORD).
**certificate** refuses unless that file is one X.509 certificate (DER, or a PEM of one) and prints its SHA-256, the
digest `apksigner verify --print-certs` names a signer by.

**compare** holds a signed APK to the staged one it was signed from. Signing with schemes v2 and v3 alone (minSdk 31
needs no v1, the JAR signature) adds zeros after the entries up to the next 4 KiB, then one APK Signing Block before
the central directory, and moves the central directory's offset; nothing else (measured 2026-12-17 on a release APK and
its copy apksigner 36.0.0 signed with `--alignment-preserved true`: 2620 zeros, a block of v2, v3 and padding). So it
refuses unless the staged APK carries no signing block and no JAR signature, the signed one's entries are the staged
ones' byte for byte — every local header and every compressed byte, in order — followed by those zeros alone, its
central directory is the staged one's, its end record differs in that offset alone, and its signing block holds a v2 and
a v3 signature and nothing but padding beside them. With `--certificate`, each of the two names exactly one signer, whose
certificate is that one byte for byte: a keystore holding any other key is refused here, after apksigner and before
anything is published.

**tools** installs the pinned build tools (`BUILD_TOOLS`) with the SDK's own sdkmanager where ANDROID_HOME lacks them,
which checks each download against Google's repository; the signing job runs it before `sign`.

**sign**: the certificate as above (Checks' copy passes `throwaway=True` from Python — no flag of the command line
reaches it: a key and certificate made here for the one call, never a release's); apksigner and zipalign of the pinned
build tools; the keystore handed from the environment to apksigner on its standard input, never written to a
file, its passwords as `env:` names, never on its command line; then
`apksigner verify` (v1 false, v2 and v3 true, one signer whose SHA-256 is the certificate's — asked as for a minimum
SDK of 24, the lowest a v2 signature alone serves: for 31 it checks the v3 signature only and reports v2 false), `zipalign -c` (4-byte
entries and 16 KiB pages for the native libraries) and **compare**. It writes `<out>/<the APK's name>`.

Its limits: the cryptography is apksigner's to verify, as it is Android's at install; this checks who signed and what.
`scripts/apk_sign_selftest.py` drives every refusal on synthetic APKs.
"""
from __future__ import annotations  # `X | None` — the repo's scripts run on Python 3.9

import argparse
import base64
import hashlib
import os
import pathlib
import re
import shutil
import struct
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import msix_sign  # noqa: E402 - its DER reader: one certificate, its subject, its digest
import repo_layout  # noqa: E402 - where the certificate lives

# The build tools whose apksigner and zipalign sign and check: the version AGP builds the APK with (src/mobile's AGP
# 9.5.1 asks for 36.0.0), so Checks' copy and the release's signature come from one tool.
BUILD_TOOLS = "36.0.0"
MIN_SDK = "31"
V2_MIN_SDK = "24"  # apksigner checks a v2 signature only for a minimum SDK below 28 (v3's); 24 is v2's own first
ENV = {"keystore": "VEYQ_APK_KEYSTORE_BASE64", "store_pass": "VEYQ_APK_KEYSTORE_PASSWORD",
       "alias": "VEYQ_APK_KEY_ALIAS", "key_pass": "VEYQ_APK_KEY_PASSWORD"}

EOCD_MAGIC = b"PK\x05\x06"
BLOCK_MAGIC = b"APK Sig Block 42"
V2, V3, PADDING = 0x7109871A, 0xF05368C0, 0x42726577
BLOCK_ALIGNMENT = 4096  # apksigner starts the signing block on a 4 KiB boundary, the entries padded with zeros up to it
JAR_SIGNATURE = re.compile(r"^META-INF/[^/]+\.(SF|RSA|DSA|EC)$", re.IGNORECASE)


class Refused(Exception):
    """A refusal: the message is the whole explanation."""


# ---- the ZIP's layout, the signing block ----------------------------------------------------------------------------

class Layout:
    """An APK split where signing touches it: the entries, the signing block (if any), the central directory, the end
    record."""

    def __init__(self, data: bytes, name: str):
        at = data.rfind(EOCD_MAGIC, max(0, len(data) - 65_557))
        if at < 0 or at + 22 > len(data):
            raise Refused(f"{name} is no ZIP: it has no end of central directory record")
        size, offset = struct.unpack_from("<II", data, at + 12)
        comment = struct.unpack_from("<H", data, at + 20)[0]
        if at + 22 + comment != len(data) or offset + size != at:
            raise Refused(f"{name}'s central directory does not end where its end record starts (a ZIP64 or a damaged "
                          f"file, which no APK of ours is)")
        self.name, self.data = name, data
        self.cd_offset, self.eocd = offset, data[at:]
        self.central = data[offset:at]
        self.block_start, self.pairs = offset, {}
        if offset >= 24 and data[offset - 16:offset] == BLOCK_MAGIC:
            (tail,) = struct.unpack_from("<Q", data, offset - 24)
            start = offset - tail - 8
            if start < 0 or struct.unpack_from("<Q", data, start)[0] != tail:
                raise Refused(f"{name}'s APK Signing Block has two sizes that disagree")
            self.block_start = start
            i, end = start + 8, offset - 24
            while i < end:
                (length,) = struct.unpack_from("<Q", data, i)
                if length < 4 or i + 8 + length > end:
                    raise Refused(f"{name}'s APK Signing Block holds a pair that runs past its end")
                (pid,) = struct.unpack_from("<I", data, i + 8)
                if pid in self.pairs:
                    raise Refused(f"{name}'s APK Signing Block holds the pair 0x{pid:08x} twice")
                self.pairs[pid] = data[i + 12:i + 8 + length]
                i += 8 + length
            if i != end:
                raise Refused(f"{name}'s APK Signing Block does not end with its last pair")
        self.entries = data[:self.block_start]

    def names(self) -> list[str]:
        out, i = [], 0
        while i < len(self.central):
            if self.central[i:i + 4] != b"PK\x01\x02":
                raise Refused(f"{self.name}'s central directory holds something that is no entry")
            n, m, k = struct.unpack_from("<HHH", self.central, i + 28)
            out.append(self.central[i + 46:i + 46 + n].decode("utf-8", "replace"))
            i += 46 + n + m + k
        return out


def _prefixed(data: bytes, what: str) -> list[bytes]:
    """A sequence of uint32-length-prefixed items, as the signature schemes write them."""
    out, i = [], 0
    while i < len(data):
        if i + 4 > len(data):
            raise Refused(f"{what} ends inside a length")
        (n,) = struct.unpack_from("<I", data, i)
        if i + 4 + n > len(data):
            raise Refused(f"{what} holds an item that runs past its end")
        out.append(data[i + 4:i + 4 + n])
        i += 4 + n
    return out


def _one(data: bytes, what: str) -> bytes:
    items = _prefixed(data, what)
    if len(items) != 1:
        raise Refused(f"{what} is not one length-prefixed item")
    return items[0]


def scheme_signers(value: bytes, scheme: str) -> list[list[bytes]]:
    """Per signer of a v2 or v3 block, its certificates (DER), the first being its own."""
    out = []
    for signer in _prefixed(_one(value, f"the {scheme} block"), f"the {scheme} block's signers"):
        if len(signer) < 4:
            raise Refused(f"a {scheme} signer is empty")
        (n,) = struct.unpack_from("<I", signer, 0)
        signed_data = signer[4:4 + n]
        if len(signed_data) != n or len(signed_data) < 8:
            raise Refused(f"a {scheme} signer's signed data runs past its end")
        (d,) = struct.unpack_from("<I", signed_data, 0)
        if 4 + d + 4 > len(signed_data):
            raise Refused(f"a {scheme} signer's digests run past its signed data")
        (c,) = struct.unpack_from("<I", signed_data, 4 + d)
        certs = signed_data[8 + d:8 + d + c]
        if len(certs) != c:
            raise Refused(f"a {scheme} signer's certificates run past its signed data")
        out.append(_prefixed(certs, f"a {scheme} signer's certificates"))
    return out


# ---- the certificate, the comparison ------------------------------------------------------------------------------

def certificate(path: pathlib.Path | None = None) -> bytes:
    """The committed signer's DER, refused unless it is one X.509 certificate."""
    path = path or repo_layout.APK_CERTIFICATE
    if not path.is_file():
        shown = path.relative_to(repo_layout.ROOT) if path.is_relative_to(repo_layout.ROOT) else path
        raise Refused(f"{shown} does not exist: the release's Android signer is not set up — its owner makes the "
                      f"release key, commits its certificate there and stores the keystore in the `android-signing` "
                      f"environment (infra/README.md § Cutting a release)")
    try:
        der = msix_sign.der_of(path.read_bytes())
        msix_sign.subject(der)
    except (msix_sign.Refused, ValueError) as e:
        raise Refused(f"{path.name} is not one X.509 certificate: {e}")
    return der


def fingerprint(der: bytes) -> str:
    return hashlib.sha256(der).hexdigest()


def unsigned(apk: pathlib.Path) -> Layout:
    """The staged APK's layout, refused if anything signed it."""
    layout = Layout(apk.read_bytes(), apk.name)
    if layout.pairs or layout.block_start != layout.cd_offset:
        raise Refused(f"{apk.name} carries an APK Signing Block already — the release signs the staged, unsigned APK")
    jar = [n for n in layout.names() if JAR_SIGNATURE.match(n)]
    if jar:
        raise Refused(f"{apk.name} carries a JAR signature ({', '.join(jar)}) — the release signs the staged, unsigned APK")
    return layout


def compare(staged: pathlib.Path, signed: pathlib.Path, cert_der: bytes | None) -> str:
    """Refused unless `signed` is `staged` with a v2 and v3 signature added (and, given `cert_der`, that certificate's);
    returns the sha256 of the entries both carry."""
    before, after = unsigned(staged), Layout(signed.read_bytes(), signed.name)
    padded = before.entries + bytes(-len(before.entries) % BLOCK_ALIGNMENT)
    if after.entries != padded:
        first = next((i for i, (a, b) in enumerate(zip(after.entries, padded)) if a != b),
                     min(len(after.entries), len(padded)))
        raise Refused(f"{signed.name}'s entries are not the staged ones byte for byte, followed by zeros up to the next "
                      f"4 KiB (they differ from byte {first} on): its payload is not the one Checks built and tested")
    if after.central != before.central:
        raise Refused(f"{signed.name}'s central directory is not the staged one's")
    if after.eocd[:16] != before.eocd[:16] or after.eocd[20:] != before.eocd[20:]:
        raise Refused(f"{signed.name}'s end record differs in more than the central directory's offset")
    if not after.pairs:
        raise Refused(f"{signed.name} carries no APK Signing Block: it is not signed")
    others = sorted(f"0x{p:08x}" for p in after.pairs if p not in (V2, V3, PADDING))
    if V2 not in after.pairs or V3 not in after.pairs or others:
        raise Refused(f"{signed.name}'s signing block holds {sorted(f'0x{p:08x}' for p in after.pairs)}: a v2 "
                      f"(0x{V2:08x}) and a v3 (0x{V3:08x}) signature and nothing but padding beside them")
    if cert_der is not None:
        for scheme, pid in (("v2", V2), ("v3", V3)):
            found = scheme_signers(after.pairs[pid], scheme)
            if len(found) != 1 or not found[0] or found[0][0] != cert_der:
                raise Refused(f"{signed.name}'s {scheme} signature is not by the committed certificate (sha256 "
                              f"{fingerprint(cert_der)}) alone: the keystore the signing job received holds another key")
    return hashlib.sha256(before.entries).hexdigest()


# ---- sign ------------------------------------------------------------------------------------------------------------

def tools() -> tuple[pathlib.Path, pathlib.Path]:
    """apksigner and zipalign of the pinned build tools."""
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not home:
        raise Refused("no ANDROID_HOME: apksigner and zipalign are the Android SDK's build tools")
    base = pathlib.Path(home) / "build-tools" / BUILD_TOOLS
    found = (base / "apksigner", base / "zipalign")
    if not all(p.is_file() for p in found):
        raise Refused(f"{base} holds no apksigner and zipalign: `sdkmanager --install \"build-tools;{BUILD_TOOLS}\"` "
                      f"installs the version this signs with")
    return found


def install_tools() -> None:
    try:
        tools()
        return
    except Refused:
        pass
    home = pathlib.Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "")
    manager = home / "cmdline-tools" / "latest" / "bin" / "sdkmanager"
    if not manager.is_file():
        raise Refused(f"no sdkmanager at {manager}: the Android SDK's command-line tools install the build tools")
    _run([str(manager), "--install", f"build-tools;{BUILD_TOOLS}"], "sdkmanager --install")
    tools()


def _run(args: list[str], what: str, env: dict | None = None, stdin: bytes | None = None) -> str:
    done = subprocess.run(args, capture_output=True, env=env, input=stdin)
    out, err = done.stdout.decode(errors="replace"), done.stderr.decode(errors="replace")
    if done.returncode != 0:
        # the tool's own words, never its command line
        raise Refused(f"{what} exited {done.returncode}: {(err or out).strip()[-600:]}")
    return out


def verified(apksigner: pathlib.Path, zipalign: pathlib.Path, apk: pathlib.Path, cert_der: bytes) -> None:
    """apksigner's and zipalign's word on a signed APK: v2 and v3 alone, one signer, that certificate, aligned."""
    said = _run([str(apksigner), "verify", "--min-sdk-version", V2_MIN_SDK, "--verbose", "--print-certs", str(apk)],
                "apksigner verify")
    for scheme, want in (("v1", "false"), ("v2", "true"), ("v3", "true")):
        if not re.search(rf"^Verified using {scheme} scheme \([^)]*\): {want}$", said, re.M):
            raise Refused(f"apksigner verify does not say {scheme} is {want}:\n{said.strip()[-600:]}")
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", said, re.M)
    if digests != [fingerprint(cert_der)]:
        raise Refused(f"apksigner verify names the signers {digests}, not the one certificate {fingerprint(cert_der)}")
    _run([str(zipalign), "-c", "-P", "16", "4", str(apk)], "zipalign -c")


def throwaway_key(work: pathlib.Path) -> tuple[dict, bytes]:
    """A keystore and its certificate made here for one signature: Checks' copy, never a release's."""
    keystore, cert = work / "throwaway.p12", work / "throwaway.der"
    password = base64.b16encode(os.urandom(16)).decode()
    _run(["keytool", "-genkeypair", "-keystore", str(keystore), "-storetype", "PKCS12", "-alias", "throwaway",
          "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2", "-dname", "CN=veyq throwaway",
          "-storepass:env", "THROWAWAY_PASS"], "keytool -genkeypair", {**os.environ, "THROWAWAY_PASS": password})
    _run(["keytool", "-exportcert", "-keystore", str(keystore), "-storetype", "PKCS12", "-alias", "throwaway",
          "-file", str(cert), "-storepass:env", "THROWAWAY_PASS"], "keytool -exportcert",
         {**os.environ, "THROWAWAY_PASS": password})
    env = {ENV["keystore"]: base64.b64encode(keystore.read_bytes()).decode(), ENV["store_pass"]: password,
           ENV["alias"]: "throwaway", ENV["key_pass"]: password}
    der = cert.read_bytes()
    keystore.unlink()
    return env, der


def sign(apk: pathlib.Path, out: pathlib.Path, throwaway: bool = False) -> pathlib.Path:
    apksigner, zipalign = tools()
    unsigned(apk)
    work = pathlib.Path(tempfile.mkdtemp(prefix="apk-sign-"))
    try:
        if throwaway:
            secrets, cert_der = throwaway_key(work)
        else:
            cert_der = certificate()
            secrets = {k: os.environ.get(k) for k in ENV.values()}
            missing = sorted(k for k, v in secrets.items() if not v)
            if missing:
                raise Refused(f"no signer: {', '.join(missing)} unset — they are the `android-signing` environment's "
                              f"secrets, and this step reads them from its own env only")
        out.mkdir(parents=True, exist_ok=True)
        signed = out / apk.name
        if signed.exists():
            raise Refused(f"{signed} exists already")
        # The keystore reaches apksigner through its standard input, never a file: apksigner reads `--ks` once with
        # one password (`env:`), so /dev/stdin serves it (measured 2026-12-17 on macOS with the throwaway key; Checks'
        # `apk` job signs its copy the same way on Linux).
        keystore = base64.b64decode(secrets[ENV["keystore"]], validate=True)
        try:
            _run([str(apksigner), "sign", "--ks", "/dev/stdin", "--ks-pass", f"env:{ENV['store_pass']}",
                  "--ks-key-alias", secrets[ENV["alias"]], "--key-pass", f"env:{ENV['key_pass']}",
                  "--v1-signing-enabled", "false", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
                  "--v4-signing-enabled", "false", "--min-sdk-version", MIN_SDK, "--alignment-preserved", "true",
                  "--out", str(signed), str(apk)],
                 "apksigner sign", {**os.environ, **{k: v for k, v in secrets.items() if k != ENV["keystore"]}},
                 stdin=keystore)
        except BaseException:
            signed.unlink(missing_ok=True)
            raise
        try:
            verified(apksigner, zipalign, signed, cert_der)
            entries = compare(apk, signed, cert_der)
        except BaseException:
            signed.unlink(missing_ok=True)
            raise
    finally:
        shutil.rmtree(work, ignore_errors=True)
    print(f"apk_sign: {signed.name} signed by {'a throwaway key' if throwaway else msix_sign.subject(cert_der)} "
          f"(sha256 {fingerprint(cert_der)}), v2 and v3 alone, aligned; every entry the staged one's (sha256 {entries})")
    return signed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("certificate").add_argument("--certificate", type=pathlib.Path, default=None)
    sub.add_parser("tools")
    k = sub.add_parser("compare")
    k.add_argument("--unsigned", type=pathlib.Path, required=True)
    k.add_argument("--signed", type=pathlib.Path, required=True)
    k.add_argument("--certificate", type=pathlib.Path, default=None)
    s = sub.add_parser("sign")
    s.add_argument("--apk", type=pathlib.Path, required=True)
    s.add_argument("--out", type=pathlib.Path, required=True)
    args = parser.parse_args()
    try:
        if args.command == "tools":
            install_tools()
            print(f"apk_sign: the build tools {BUILD_TOOLS}: {', '.join(str(t) for t in tools())}")
        elif args.command == "certificate":
            der = certificate(args.certificate)
            print(f"apk_sign: {msix_sign.subject(der)}, sha256 {fingerprint(der)}")
        elif args.command == "compare":
            der = None if args.certificate is None else certificate(args.certificate)
            entries = compare(args.unsigned, args.signed, der)
            print(f"apk_sign: {args.signed.name} is {args.unsigned.name} signed"
                  f"{'' if der is None else f' by sha256 {fingerprint(der)}'}; entries sha256 {entries}")
        else:
            sign(args.apk, args.out)
    except Refused as e:
        print(f"apk_sign: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
