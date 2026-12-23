// Writes what the website shows about Kuncira into a folder, so that nothing there is typed by hand:
//   node tools/export-site.mjs <folder>            the tests to run in the browser, colors, logo, networks and their servers
//   node tools/export-site.mjs <folder> --shots    also new pictures of the app (needs CHROMIUM_PATH or an installed browser)
// The commit is written down too, so everything must be committed first.
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { bandEdge, keyBlade } from '../web/src/lib/account-key.ts'
import { ICONS } from '../web/src/lib/ui/icons.ts'

const root = fileURLToPath(new URL('..', import.meta.url))
const target = process.argv[2] && resolve(process.argv[2])
if (!target || target.startsWith('--')) { console.error('Usage: node tools/export-site.mjs <folder> [--shots]'); process.exit(2) }
const git = (...args) => execFileSync('git', args, { cwd: root, encoding: 'utf8' }).trim()
if (git('status', '--porcelain')) { console.error('Commit your changes first: the website names the commit that its files come from.'); process.exit(1) }
const json = (path) => JSON.parse(readFileSync(join(root, path), 'utf8'))
const web = join(root, 'web')
const run = (args, env = {}) => execFileSync('pnpm', ['exec', ...args], { cwd: web, stdio: ['ignore', 'ignore', 'inherit'], env: { ...process.env, ...env } })
mkdirSync(target, { recursive: true })

// The website tells people to rebuild this file and to compare its checksum. So it is built twice: here, and in a new clone
// in another folder, with the commands from docs/live-test.md.
const LIVE_TEST = ['vite', 'build', '--config', 'vite.live-test.config.ts', '--logLevel', 'error']
const sha256 = (path) => createHash('sha256').update(readFileSync(path)).digest('hex')
run(LIVE_TEST)
const fresh = mkdtempSync(join(tmpdir(), 'kuncira-'))
try {
  execFileSync('git', ['clone', '--quiet', root, fresh])
  const there = { cwd: join(fresh, 'web'), stdio: ['ignore', 'ignore', 'inherit'] }
  execFileSync('pnpm', ['install', '--frozen-lockfile', '--ignore-scripts', '--silent'], there)
  execFileSync('pnpm', ['exec', ...LIVE_TEST], there)
  if (sha256(join(fresh, 'web/dist/live-test.js')) !== sha256(join(web, 'dist/live-test.js'))) throw new Error('live-test.js is different in a new clone, so nobody could verify it')
} finally { rmSync(fresh, { recursive: true, force: true }) }
cpSync(join(web, 'dist/live-test.js'), join(target, 'live-test.js'))
cpSync(join(web, 'src/tokens.css'), join(target, 'tokens.css'))
// The licenses of everything inside live-test.js, and of the fonts.
cpSync(join(web, 'static/licenses.txt'), join(target, 'licenses.txt'))
if (process.argv.includes('--shots')) {
  run(['vite', 'build', '--logLevel', 'error'])
  run(['playwright', 'test', '--trace', 'off', '--project=phone', '--reporter=dot', 'site-shots'], { KUNCIRA_SHOTS: join(target, 'shots') })
}

const host = (url) => new URL(url).host
const { networks } = json('shared/networks.json')
/** The function that makes every wallet, quoted as it is. */
const quoted = 'web/src/lib/vault/entropy.ts'
const lines = readFileSync(join(root, quoted), 'utf8').split('\n')
const from = lines.findIndex((l) => l.startsWith('/** Reads the system'))
const to = lines.indexOf('}', from)
if (from < 0 || to < 0) throw new Error(`${quoted}: the quoted function has moved`)
const data = {
  logo: json('design/logo/parts.json'),
  // A drawing for each network, made like the key of an account. See docs/account-key.md.
  networks: networks.map((n) => ({
    id: n.id, name: n.name, testnet: n.testnet, family: n.family.replace('-testnet', ''), coins: [n.native.symbol, ...n.tokens.map((t) => t.symbol)],
    servers: [...new Set([...n.rpc, ...(n.history ?? [])].map(host))], explorer: host(n.explorer.address.replace(/\{.*/, '')), key: keyBlade(`kuncira ${n.id}`),
  })),
  icons: ICONS,
  code: { path: quoted, line: from + 1, text: lines.slice(from, to + 1).join('\n') },
  edge: { width: 56 * 48, path: bandEdge('kuncira', 48) },
}
writeFileSync(join(target, 'kuncira.json'), `${JSON.stringify(data, null, 1)}\n`)

const shots = existsSync(join(target, 'shots')) ? readdirSync(join(target, 'shots')).sort().map((f) => `shots/${f}`) : []
const source = { commit: git('rev-parse', 'HEAD'), date: git('log', '-1', '--format=%cs'), files: Object.fromEntries(['live-test.js', 'tokens.css', 'licenses.txt', 'kuncira.json', ...shots].map((f) => [f, sha256(join(target, f))])) }
writeFileSync(join(target, 'source.json'), `${JSON.stringify(source, null, 1)}\n`)
console.log(`site: ${Object.keys(source.files).length} files from commit ${source.commit.slice(0, 12)}`)
console.log(`live-test.js ${source.files['live-test.js']}`)
