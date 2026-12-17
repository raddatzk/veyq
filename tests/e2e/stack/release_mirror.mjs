// The stub release mirror's static file server (tests/e2e/stack/docker-compose.e2e.yml, service `release-mirror`):
// serves <dir> read-only on 0.0.0.0:<port>, GET and HEAD, files only. The app's mirror reader (`ReleaseFeed.Mirror`)
// asks for `releases.json` and `<tag>/manifest.json`; anything else is a 404, and a path that leaves <dir> is never
// opened. In Node because the Playwright image it runs in carries no Python from v1.66 on (nss_trust_root.mjs says
// why); it was `python3 -m http.server`.
//
// Usage: node release_mirror.mjs <dir> <port>
import { createServer } from 'node:http'
import { readFile } from 'node:fs/promises'
import { extname, resolve, sep } from 'node:path'

const [dir, port] = process.argv.slice(2)
if (!dir || !port) {
  console.error('usage: node release_mirror.mjs <dir> <port>')
  process.exit(2)
}
const root = resolve(dir)
const TYPES = { '.json': 'application/json' }

createServer(async (request, response) => {
  const answer = (status, body, type = 'text/plain; charset=utf-8') => {
    response.writeHead(status, { 'Content-Type': type, 'Content-Length': body.length })
    response.end(request.method === 'HEAD' ? undefined : body)
    console.log(`release-mirror: ${request.method} ${request.url} ${status}`)
  }
  if (request.method !== 'GET' && request.method !== 'HEAD') return answer(405, Buffer.from('method not allowed\n'))
  let file
  try {
    file = resolve(root, '.' + decodeURIComponent(new URL(request.url, 'http://mirror').pathname))
  } catch {
    return answer(400, Buffer.from('bad path\n'))
  }
  if (!file.startsWith(root + sep)) return answer(404, Buffer.from('not found\n'))
  try {
    answer(200, await readFile(file), TYPES[extname(file)] ?? 'application/octet-stream')
  } catch {
    answer(404, Buffer.from('not found\n'))
  }
}).listen(Number(port), '0.0.0.0', () => console.log(`release-mirror: serving ${root} on 0.0.0.0:${port}`))
