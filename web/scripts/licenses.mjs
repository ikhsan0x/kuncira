// Collects the license texts of everything that ships inside the web app. With --check it only confirms the file is up to date.
import { execFileSync } from 'node:child_process'
import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

const root = new URL('..', import.meta.url).pathname
const listed = JSON.parse(execFileSync('pnpm', ['licenses', 'list', '--prod', '--json'], { cwd: root, encoding: 'utf8' }))
// Svelte and SvelteKit are build tools, but their runtime is part of the result.
const runtime = ['svelte', '@sveltejs/kit', 'esm-env', 'clsx', 'devalue'].map((name) => ({ name, paths: [join(root, 'node_modules', name), join(root, 'node_modules/svelte/node_modules', name)] }))
const packages = new Map()
function add(path) {
  if (!existsSync(join(path, 'package.json'))) return
  const { name, version, license } = JSON.parse(readFileSync(join(path, 'package.json'), 'utf8'))
  const file = readdirSync(path).find((f) => /^licen[cs]e/i.test(f))
  packages.set(`${name}@${version}`, { license, text: file ? readFileSync(join(path, file), 'utf8').trim() : '' })
}
for (const p of Object.values(listed).flat()) for (const path of p.paths) add(path)
for (const p of runtime) for (const path of p.paths) add(path)

const text = [
  'Kuncira is licensed under the GNU General Public License v3.0.',
  'Source code: https://github.com/ikhsan0x/kuncira',
  '', 'It includes the following software.',
  ...[...packages].sort(([a], [b]) => (a < b ? -1 : 1)).map(([name, p]) => `\n${'-'.repeat(72)}\n${name} (${p.license})\n\n${p.text}`),
].join('\n') + '\n'
const out = join(root, 'static/licenses.txt')
if (!process.argv.includes('--check')) { writeFileSync(out, text); console.log(`${packages.size} licenses`) } else if (!existsSync(out) || readFileSync(out, 'utf8') !== text) { console.error('stale: web/static/licenses.txt, run node scripts/licenses.mjs in web'); process.exit(1) } else console.log(`licenses.txt: up to date (${packages.size} packages)`)
