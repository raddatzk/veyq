#!/usr/bin/env python3
"""Offline self-test of `scripts/apk_sign.py` (ADR 0164 decisions 4 and 5): the committed signer and the signed APK's
comparison, on certificates and APKs written here — the APK Signing Block laid out as apksigner lays it (zeros to the
next 4 KiB, the block, the central directory moved), no Android SDK. One pair in which signing holds, and one forgery
per refusal, each of which must name what it saw. `checks.yml`'s `guards` job runs it.

    python3 scripts/apk_sign_selftest.py

What it cannot see: apksigner, and a real signature (Checks' `apk` job signs a real release APK with a throwaway key
through the same `sign`, and `compare` was measured on such a pair, 2026-12-17).
"""
from __future__ import annotations

import io
import pathlib
import struct
import sys
import tempfile
import zipfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import apk_sign as aps  # noqa: E402
failures: list[str] = []


def der(tag: int, content: bytes) -> bytes:
    n = len(content)
    length = bytes([n]) if n < 0x80 else bytes([0x80 | ((n.bit_length() + 7) // 8)]) + n.to_bytes((n.bit_length() + 7) // 8, "big")
    return bytes([tag]) + length + content


def cert(common_name: str, serial: int) -> bytes:
    """A certificate the DER reader takes: version, serial, algorithm, issuer = subject (one CN), validity, key."""
    alg = der(0x30, der(0x06, bytes.fromhex("2a864886f70d01010b")) + b"\x05\x00")
    subject = der(0x30, der(0x31, der(0x30, der(0x06, b"\x55\x04\x03") + der(0x0C, common_name.encode()))))
    tbs = der(0x30, der(0xA0, der(0x02, b"\x02")) + der(0x02, serial.to_bytes(2, "big")) + alg + subject
              + der(0x30, b"") + subject + der(0x30, b""))
    return der(0x30, tbs + alg + der(0x03, b"\x00sig"))


OURS = cert("veyq release", 11)
OTHER = cert("someone else", 12)


def check(label: str, condition: bool, detail: str = "") -> None:
    if not condition:
        failures.append(f"{label}{': ' + detail if detail else ''}")


def refusal(fn, *args) -> str:
    try:
        fn(*args)
    except aps.Refused as e:
        return str(e)
    return ""


def apk(files: dict[str, bytes]) -> bytes:
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        for n, data in files.items():
            z.writestr(zipfile.ZipInfo(n), data, compress_type=zipfile.ZIP_STORED if n.endswith(".arsc") else zipfile.ZIP_DEFLATED)
    return out.getvalue()


def lp(*items: bytes) -> bytes:
    return b"".join(struct.pack("<I", len(i)) + i for i in items)


def scheme(certs: list[list[bytes]], v3: bool) -> bytes:
    """A v2 or v3 block's value: per signer its signed data (digests, certificates, …), signatures and public key."""
    signers = []
    for chain in certs:
        signed_data = lp(lp(b"digest"), lp(*chain)) + (struct.pack("<II", 31, 0x7FFFFFFF) if v3 else b"") + lp()
        signers.append(lp(signed_data) + (struct.pack("<II", 31, 0x7FFFFFFF) if v3 else b"") + lp(lp(b"sig")) + lp(b"key"))
    return lp(lp(*signers))


def signed(unsigned: bytes, pairs: dict[int, bytes], pad: bool = True, extra_eocd: bool = False) -> bytes:
    at = unsigned.rfind(aps.EOCD_MAGIC)
    size, offset = struct.unpack_from("<II", unsigned, at + 12)
    entries, central, eocd = unsigned[:offset], unsigned[offset:at], bytearray(unsigned[at:])
    if pad:
        entries += bytes(-len(entries) % aps.BLOCK_ALIGNMENT)
    body = b"".join(struct.pack("<QI", len(v) + 4, k) + v for k, v in pairs.items())
    total = len(body) + 8 + 16
    block = struct.pack("<Q", total) + body + struct.pack("<Q", total) + aps.BLOCK_MAGIC
    struct.pack_into("<I", eocd, 16, len(entries) + len(block))
    if extra_eocd:
        struct.pack_into("<H", eocd, 8, struct.unpack_from("<H", eocd, 8)[0])  # same count; the comment changes below
        eocd[-2:] = b"\x00\x00"
        eocd = eocd[:-2] + b"\x01\x00" + b"x"
    return entries + block + central + bytes(eocd)


GOOD = {aps.V2: scheme([[OURS]], False), aps.V3: scheme([[OURS]], True), aps.PADDING: bytes(40)}
FILES = {"AndroidManifest.xml": b"<manifest/>" * 50, "resources.arsc": b"\x02\x00" * 300, "classes.dex": b"dex\n" * 900}

with tempfile.TemporaryDirectory() as tmp:
    d = pathlib.Path(tmp)
    staged = d / "veyq-1.9.apk"
    staged.write_bytes(apk(FILES))

    def write(label: str, data: bytes) -> pathlib.Path:
        p = d / f"{label}.apk"
        p.write_bytes(data)
        return p

    good = write("good", signed(staged.read_bytes(), GOOD))
    check("a v2 and v3 signature by the committed certificate holds", refusal(aps.compare, staged, good, OURS) == "",
          refusal(aps.compare, staged, good, OURS))
    check("without a certificate, the payload alone is held", refusal(aps.compare, staged, good, None) == "")

    cases = [
        ("a staged APK that is signed already", (good, good, OURS), "already"),
        ("a staged APK with a JAR signature", (write("jar", apk({**FILES, "META-INF/CERT.RSA": b"x"})), good, OURS),
         "JAR signature"),
        ("an entry changed by signing",
         (staged, write("changed", signed(apk({**FILES, "classes.dex": b"dex\n" * 899 + b"DEX\n"}), GOOD)), OURS),
         "byte for byte"),
        ("an entry added by signing", (staged, write("added", signed(apk({**FILES, "extra.txt": b"x"}), GOOD)), OURS),
         "byte for byte"),
        ("no zeros before the block", (staged, write("unpadded", signed(staged.read_bytes(), GOOD, pad=False)), OURS),
         "byte for byte"),
        ("an end record changed beyond the offset",
         (staged, write("comment", signed(staged.read_bytes(), GOOD, extra_eocd=True)), OURS), "end record"),
        ("no signature at all", (staged, write("bare", staged.read_bytes()), OURS), ""),
        ("a v2 signature alone", (staged, write("v2", signed(staged.read_bytes(), {aps.V2: GOOD[aps.V2]})), OURS),
         "a v3"),
        ("a v3 signature alone", (staged, write("v3", signed(staged.read_bytes(), {aps.V3: GOOD[aps.V3]})), OURS),
         "a v2"),
        ("a further block beside the signatures (Play's dependency info)",
         (staged, write("deps", signed(staged.read_bytes(), {**GOOD, 0x504B4453: b"opaque"})), OURS), "0x504b4453"),
        ("another key's signature",
         (staged, write("other", signed(staged.read_bytes(), {aps.V2: scheme([[OTHER]], False),
                                                               aps.V3: scheme([[OTHER]], True)})), OURS),
         "not by the committed certificate"),
        ("another key's v3 beside our v2",
         (staged, write("mixed", signed(staged.read_bytes(), {aps.V2: GOOD[aps.V2], aps.V3: scheme([[OTHER]], True)})),
          OURS), "v3 signature is not"),
        ("a second signer beside ours",
         (staged, write("two", signed(staged.read_bytes(), {aps.V2: scheme([[OURS], [OTHER]], False),
                                                             aps.V3: GOOD[aps.V3]})), OURS), "v2 signature is not"),
        ("a damaged signing block",
         (staged, write("torn", good.read_bytes()[:-60 - len(staged.read_bytes())] + good.read_bytes()[-len(staged.read_bytes()):]),
          OURS), ""),
    ]
    for label, args, says in cases:
        said = refusal(aps.compare, *args)
        check(f"{label} is refused", bool(said) and says in said, said or "not refused")

    # the committed certificate: one X.509 certificate, DER or PEM; a missing file names the owner's step
    der_file, pem_file, junk = d / "c.der", d / "c.pem", d / "junk.der"
    der_file.write_bytes(OURS)
    pem_file.write_bytes(b"-----BEGIN CERTIFICATE-----\n" + __import__("base64").encodebytes(OURS)
                         + b"-----END CERTIFICATE-----\n")
    junk.write_bytes(b"\x30\x03\x02\x01\x01")
    check("a DER certificate is read", refusal(aps.certificate, der_file) == "")
    check("a PEM certificate is read as its DER", aps.certificate(pem_file) == OURS if not refusal(aps.certificate, pem_file)
          else False)
    check("no certificate file is refused with the owner's step", "android-signing" in refusal(aps.certificate, d / "none.der"))
    check("a file that is no certificate is refused", "not one X.509" in refusal(aps.certificate, junk))

    # sign: no secrets, no signer — and nothing is written
    import os
    saved = {k: os.environ.pop(k, None) for k in aps.ENV.values()}
    try:
        tools, aps.tools = aps.tools, lambda: (d / "apksigner", d / "zipalign")
        certificate, aps.certificate = aps.certificate, lambda path=None: OURS
        said = refusal(aps.sign, staged, d / "out")
        check("a release without the environment's secrets is refused", "android-signing" in said, said)
        check("and writes nothing", not (d / "out" / staged.name).exists())
    finally:
        aps.tools, aps.certificate = tools, certificate
        os.environ.update({k: v for k, v in saved.items() if v is not None})

if failures:
    print("APK SIGNING SELF-TEST FAILED:")
    for f in failures:
        print("  -", f)
    sys.exit(1)
print(f"apk signing self-test OK: one signed pair held, {len(cases)} forgeries refused, the certificate read and refused")
