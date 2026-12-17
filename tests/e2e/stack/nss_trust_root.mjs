// Trust ONE root in Chromium's NSS database, inside the Playwright image, with no `certutil` (ADR 0090 decision 3).
//
// Runs as the browser container's first step (tests/e2e/stack/docker-compose.e2e.yml, service `browser`), before
// Playwright: it creates <db> (Chromium on Linux reads `$HOME/.pki/nssdb`) and imports the run's Pebble root into it as
// a trusted TLS issuer (`C,,`, what `certutil -A -t "C,,"` sets). Nothing else is trusted beyond Chromium's own root
// store, so a certificate that does not chain to this run's Pebble — Traefik's default one above all — fails the
// navigation.
//
// Why not `certutil`: it is `libnss3-tools`, which the Playwright image does not carry; installing it would need the
// network at run time (the run needs none once its images are pulled) or a derived image of our own. The image does
// carry `libnss3` — Chromium links it — so this calls the NSS functions `certutil -A` itself calls.
//
// Why Node and not Python, against the repository's rule: the image carries no Python from v1.66 on. Its Node used to
// come from NodeSource's `nodejs` package, which pulled python3 in; v1.66 unpacks nodejs.org's tarball instead
// (measured 2026-12-17 in mcr.microsoft.com/playwright:v1.66.0-noble: `command -v python3` finds nothing, Node is
// 26.15.0). Node is the one interpreter the image must carry, so the call goes through `node:ffi` (Node 26.1 on).
// `node:ffi` is Stability 1 (experimental): the image pins Node by digest, and a Node whose FFI moved is red here,
// loudly, before any test — as is a Playwright image that drops libnss3.
//
// Usage: node nss_trust_root.mjs <root.pem> <db-dir>
import { X509Certificate } from 'node:crypto'
import { mkdirSync, readFileSync } from 'node:fs'
import { dlopen } from 'node:ffi'

const NICKNAME = 'veyq-e2e-pebble-root'
const TRUST = 'C,,' // a trusted CA for TLS servers; nothing for email or code signing

const [pemPath, dbDir] = process.argv.slice(2)
if (!pemPath || !dbDir) {
  console.error('usage: node nss_trust_root.mjs <root.pem> <db-dir>')
  process.exit(2)
}

let der
try {
  der = new X509Certificate(readFileSync(pemPath, 'ascii')).raw
} catch (error) {
  console.error(`nss_trust_root: ${pemPath} is not a certificate: ${error.message}`)
  process.exit(1)
}
mkdirSync(dbDir, { recursive: true, mode: 0o700 })

// Pointers come back as bigint; SECStatus and PRBool are C ints. CK_OBJECT_HANDLE is an unsigned long: 64 bits on
// every Linux the image is built for (amd64, arm64).
const nss = dlopen('libnss3.so', {
  NSS_InitReadWrite: { arguments: ['string'], return: 'int32' },
  PK11_GetInternalKeySlot: { arguments: [], return: 'pointer' },
  PK11_NeedUserInit: { arguments: ['pointer'], return: 'int32' },
  PK11_InitPin: { arguments: ['pointer', 'string', 'string'], return: 'int32' },
  PK11_ImportCert: { arguments: ['pointer', 'pointer', 'uint64', 'string', 'int32'], return: 'int32' },
  CERT_DecodeTrustString: { arguments: ['buffer', 'string'], return: 'int32' },
  CERT_GetDefaultCertDB: { arguments: [], return: 'pointer' },
  CERT_ChangeCertTrust: { arguments: ['pointer', 'pointer', 'buffer'], return: 'int32' },
  CERT_DestroyCertificate: { arguments: ['pointer'], return: 'void' },
  PK11_FreeSlot: { arguments: ['pointer'], return: 'void' },
  NSS_Shutdown: { arguments: [], return: 'int32' },
  PORT_GetError: { arguments: [], return: 'int32' },
}).functions
// Where NSS exports CERT_DecodeCertFromPackage.
const smime = dlopen('libsmime3.so', {
  CERT_DecodeCertFromPackage: { arguments: ['buffer', 'int32'], return: 'pointer' },
}).functions

function fail(what) {
  console.error(`nss_trust_root: ${what} failed, NSS error ${nss.PORT_GetError()}`)
  process.exit(1)
}

function ok(status, what) {
  if (status !== 0) fail(what) // SECSuccess
}

ok(nss.NSS_InitReadWrite(`sql:${dbDir}`), 'NSS_InitReadWrite')
const slot = nss.PK11_GetInternalKeySlot()
if (slot === 0n) fail('PK11_GetInternalKeySlot')
if (nss.PK11_NeedUserInit(slot)) {
  // A fresh db: an empty password, as `certutil -N --empty-password`.
  ok(nss.PK11_InitPin(slot, null, ''), 'PK11_InitPin')
}
const cert = smime.CERT_DecodeCertFromPackage(der, der.length)
if (cert === 0n) fail(`CERT_DecodeCertFromPackage of ${pemPath}`)
ok(nss.PK11_ImportCert(slot, cert, 0, NICKNAME, 0), 'PK11_ImportCert')
const trust = Buffer.alloc(12) // CERTCertTrust: three unsigned ints, the ssl, email and object-signing flags
ok(nss.CERT_DecodeTrustString(trust, TRUST), 'CERT_DecodeTrustString')
ok(nss.CERT_ChangeCertTrust(nss.CERT_GetDefaultCertDB(), cert, trust), 'CERT_ChangeCertTrust')
nss.CERT_DestroyCertificate(cert)
nss.PK11_FreeSlot(slot)
ok(nss.NSS_Shutdown(), 'NSS_Shutdown')
console.log(`nss_trust_root: ${pemPath} trusted (${TRUST}) in sql:${dbDir}`)
