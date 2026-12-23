// Offline checks: design contrast, network list shape, dependency pins and licenses, and random number sources.
import { execFileSync } from 'node:child_process'
import { existsSync, readdirSync, readFileSync } from 'node:fs'
import { join, relative } from 'node:path'
import { fileURLToPath } from 'node:url'
import { isAddress } from '@solana/kit'
import { Address } from '@ton/core'
import { TronWeb } from 'tronweb'
import { getAddress } from 'viem'

const root = process.env.KUNCIRA_ROOT ?? fileURLToPath(new URL('..', import.meta.url))
const json = (path) => JSON.parse(readFileSync(join(root, path), 'utf8'))
const problems = []
const need = (ok, message) => { if (!ok) problems.push(message) }

// WCAG contrast for every declared text pair, in both themes.
const tokens = json('design/tokens.json')
const luminance = (color) => {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(color.slice(i, i + 2), 16) / 255).map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4))
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}
need(Object.keys(tokens.color.light).join() === Object.keys(tokens.color.dark).join(), 'tokens: light and dark must define the same colors')
for (const [theme, colors] of Object.entries(tokens.color)) for (const [fg, bg] of tokens.contrast.pairs) {
  const [a, b] = [luminance(colors[fg]), luminance(colors[bg])].sort((x, y) => y - x)
  const ratio = (a + 0.05) / (b + 0.05)
  need(ratio >= tokens.contrast.minimum, `tokens: ${theme} ${fg} on ${bg} is ${ratio.toFixed(2)}`)
}

// Network list.
const { networks, multicall3 } = json('shared/networks.json')
const checksummed = (a) => { try { return getAddress(a) === a } catch { return false } }
need(checksummed(multicall3), 'networks: multicall3 checksum')
need(new Set(networks.map((n) => n.chainId)).size === networks.length, 'networks: duplicate chain ID')
for (const n of networks) {
  need(n.rpc.length >= 2 || n.testnet, `${n.id}: needs a fallback RPC server`)
  for (const url of [...n.rpc, n.explorer.address, n.explorer.transaction]) need(url.startsWith('https://'), `${n.id}: ${url} is not https`)
  need(n.explorer.address.includes('{address}') && n.explorer.transaction.includes('{hash}'), `${n.id}: explorer template`)
  need(!n.l1FeeOracle || checksummed(n.l1FeeOracle), `${n.id}: fee oracle checksum`)
  need(new Set(n.tokens.map((t) => t.address)).size === n.tokens.length, `${n.id}: duplicate token`)
  for (const t of n.tokens) need((n.family === 'solana' ? isAddress(t.address) : n.family === 'tron' ? TronWeb.isAddress(t.address) : n.family.startsWith('sui') ? /^0x[0-9a-f]{64}::\w+::\w+$/.test(t.address) : n.family === 'ton' ? Address.isFriendly(t.address) && /^(classic|status):[0-9a-f]{64}:\d+$/.test(t.program) : checksummed(t.address)) && t.issuer, `${n.id} ${t.symbol}: checksum or issuer`)
  for (const f of [n.native.usdFeed, ...n.tokens.map((t) => t.usdFeed)]) need(!f || (checksummed(f.address) && f.maxAgeSeconds > 0), `${n.id}: price feed`)
}

// Exact versions only, and licenses that can ship inside a GPL-3.0 app.
const ALLOWED = new Set(['MIT', 'ISC', 'Apache-2.0', 'BSD-2-Clause', 'BSD-3-Clause', '0BSD', 'OFL-1.1', 'CC0-1.0', 'Unlicense', 'MPL-2.0', 'GPL-3.0-only', 'GPL-3.0-or-later', 'BlueOak-1.0.0'])
// Names no license, and is only used by the TON sandbox in tests. It must never become part of an app.
const TEST_ONLY = new Set(['@tonstudio/parser-runtime'])
const licensed = (text) => text.replace(/[()]/g, '').split(/ OR /i).some((option) => option.split(/ AND /i).every((l) => ALLOWED.has(l.trim())))
for (const dir of ['tools', 'web']) {
  if (!existsSync(join(root, dir, 'package.json'))) continue
  const pkg = json(`${dir}/package.json`)
  for (const [name, version] of Object.entries({ ...pkg.dependencies, ...pkg.devDependencies })) need(/^\d+\.\d+\.\d+$/.test(version), `${dir}: pin ${name} to an exact version, not ${version}`)
  const licenses = JSON.parse(execFileSync('pnpm', ['licenses', 'list', '--json'], { cwd: join(root, dir), encoding: 'utf8' }))
  const shipped = Object.values(JSON.parse(execFileSync('pnpm', ['licenses', 'list', '--prod', '--json'], { cwd: join(root, dir), encoding: 'utf8' }) || '{}')).flat()
  if (dir === 'web') need(!shipped.some((p) => TEST_ONLY.has(p.name)), 'web: a package that is only for tests became part of the app')
  for (const [license, packages] of Object.entries(licenses)) need(licensed(license) || packages.every((p) => TEST_ONLY.has(p.name)), `${dir}: ${packages.map((p) => p.name).join(', ')} uses "${license}", which is not on the allowed list`)
}
const catalog = 'android/gradle/libs.versions.toml'
if (existsSync(join(root, catalog))) for (const [, name, version] of readFileSync(join(root, catalog), 'utf8').split('[libraries]')[0].matchAll(/^([\w-]+)\s*=\s*"(.*)"/gm)) need(/^[\d.]+$/.test(version), `${catalog}: pin ${name} to an exact, stable version, not ${version}`)

// Keys may only come from the system's cryptographic generator. There is no way to silence this rule.
const WEAK = [
  [/\bMath\s*(\.\s*random|\[\s*['"]random)/, 'Math.random'],
  [/=\s*((globalThis|window|self)\.)?Math\b(?!\s*[.[])|\bMath\s*\[(?!\s*['"])/, 'an alias of Math, which can hide Math.random,'],
  [/\bpseudoRandomBytes\b/, 'pseudoRandomBytes'],
  [/\bkotlin\.random\b|\bRandom\.(Default|next\w*)\b|(?<!Secure)\bRandom\s*\(/, 'kotlin.random or java.util.Random'],
  [/\bjava\.util\.(Random|SplittableRandom)\b|\bThreadLocalRandom\b|\bSplittableRandom\b/, 'java.util random classes'],
  [/\bSHA1PRNG\b|\bSecureRandom\.getInstance\s*\(|\.setSeed\s*\(|\bSecureRandom\s*\(\s*[^)\s]/, 'a seeded or named SecureRandom'],
]
const SKIP = new Set(['node_modules', 'build', 'dist', '.svelte-kit', '.gradle', '.git', '.kotlin'])
let scanned = 0
function scan(dir) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name)
    if (entry.isDirectory()) { if (!SKIP.has(entry.name)) scan(path); continue }
    if (!/\.(m?[jt]s|svelte|kts?|java|html)$/.test(entry.name) || entry.name === 'check-static.mjs') continue
    scanned++
    readFileSync(path, 'utf8').split('\n').forEach((line, i) => {
      for (const [pattern, name] of WEAK) need(!pattern.test(line), `${relative(root, path)}:${i + 1}: ${name} is not allowed`)
    })
  }
}
for (const dir of ['tools', 'web', 'android']) if (existsSync(join(root, dir))) scan(join(root, dir))

for (const p of problems) console.error('problem: ' + p)
console.log(problems.length ? `static checks: ${problems.length} problems` : `static checks: ok (${tokens.contrast.pairs.length * 2} contrast pairs, ${networks.length} networks, ${scanned} source files)`)
process.exit(problems.length ? 1 : 0)
