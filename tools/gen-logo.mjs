// Draws the logo from the numbers below and writes it for the web, Android and the README. docs/logo.md explains the shape.
// With --check it only confirms that the geometry is exact and that every file is up to date.
import { readFileSync, writeFileSync } from 'node:fs'

const root = new URL('../', import.meta.url)
const json = (path) => JSON.parse(readFileSync(new URL(path, root), 'utf8'))
const { light, dark } = json('design/tokens.json').color
const alphabet = json('design/logo/letters.json')

// --- geometry, on a grid of 64 by 64 ---

const MODULE = 4
const AREA = [4, 60] // the symbol fills this square
const RING = { x: 48, y: 16, outer: 12, inner: 4 }
const PARTS = {
  stem: [[4, 4], [16, 4], [16, 60], [4, 60]],
  // The shaft of the key ends inside the stem, so that it can turn there in the opening animation.
  shaft: [[8, 48], [40, 16], [48, 24], [16, 56]],
  leg: [[28, 44], [36, 36], [60, 60], [44, 60]],
}
// The same shape as one outline: the ring, and everything else.
const BODY = [[4, 4], [16, 4], [16, 40], [40, 16], [48, 24], [36, 36], [60, 60], [44, 60], [28, 44], [16, 56], [16, 60], [4, 60]]
const LETTERS = { left: 62.5, baseline: 60, height: 56, tracking: -0.4 }

const problems = []
const need = (ok, message) => { if (!ok) problems.push(message) }
for (const [name, points] of Object.entries({ ...PARTS, body: BODY })) points.forEach(([x, y], i) => {
  const [a, b] = points[(i + 1) % points.length]
  need(x % MODULE === 0 && y % MODULE === 0, `${name}: ${x},${y} is off the grid`)
  need(x >= AREA[0] && y >= AREA[0] && x <= AREA[1] && y <= AREA[1], `${name}: ${x},${y} is outside the area`)
  need(a === x || b === y || Math.abs(a - x) === Math.abs(b - y), `${name}: the line from ${x},${y} to ${a},${b} is not at 0, 45 or 90 degrees`)
})
need(Object.values(RING).every((n) => n % MODULE === 0) && RING.x + RING.outer === AREA[1] && RING.y - RING.outer === AREA[0], 'ring: off the grid or outside the area')

const n = (v) => String(Number(v.toFixed(2)))
const polygon = (points) => points.map(([x, y], i) => `${i ? 'L' : 'M'}${x} ${y}`).join('') + 'z'
// The hole runs the other way round, so it stays open with the usual fill rule.
const circle = (r, sweep) => `M${RING.x - r} ${RING.y}a${r} ${r} 0 0 ${sweep} ${2 * r} 0a${r} ${r} 0 0 ${sweep} ${-2 * r} 0z`
const symbol = circle(RING.outer, 1) + circle(RING.inner, 0) + polygon(BODY)

const scale = LETTERS.height / alphabet.capHeight
let x = LETTERS.left
const letters = [...'uncira'].map((letter) => {
  const { advance, path } = alphabet.letters[letter]
  const placed = { left: x, right: x + advance * scale, path: path.replace(/([MLQ])([^MLQz]*)/g, (_, step, args) => step + args.split(' ').map((v, i) => n(v * scale + (i % 2 ? LETTERS.baseline : x))).join(' ')) }
  x = placed.right + LETTERS.tracking
  return placed
})
const right = Math.ceil(x + 1)

// --- files ---

const note = 'Written by tools/gen-logo.mjs. Do not edit.'
const svg = (box, body) => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${box}">\n  <!-- ${note} -->\n${body}</svg>\n`
const path = (d, fill) => `  <path fill="${fill}" d="${d}"/>\n`
const word = letters.map((l) => l.path).join('')
const only = (color) => svg('0 0 64 64', path(symbol, color))
const full = (mark, ink) => svg(`0 0 ${right + 3} 64`, path(symbol, mark) + path(word, ink))

// An adaptive icon is 108 wide. Launchers may cut it down to a circle of radius 33.
const ICON = 0.8
need(Math.hypot(28, 28) * ICON <= 33, 'icon: the symbol leaves the safe circle')
const vector = (color) => `<?xml version="1.0" encoding="utf-8"?>
<!-- ${note} -->
<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <group android:scaleX="${ICON}" android:scaleY="${ICON}" android:translateX="${n(54 - 32 * ICON)}" android:translateY="${n(54 - 32 * ICON)}">
        <path android:fillColor="${color}" android:pathData="${symbol}" />
    </group>
</vector>
`
const tile = (radius, size) => svg('0 0 512 512', `  <rect width="512" height="512" rx="${radius}" fill="${light.band}"/>\n  <path fill="${light.key}" transform="translate(${n(256 - 32 * size)} ${n(256 - 32 * size)}) scale(${size})" d="${symbol}"/>\n`)

const files = {
  'design/logo/symbol.svg': only(light.band),
  'design/logo/symbol-dark.svg': only(dark.key),
  'design/logo/symbol-mono.svg': only('#000000'),
  'design/logo/kuncira.svg': full(light.band, light.text),
  'design/logo/kuncira-dark.svg': full(dark.key, dark.text),
  'design/logo/kuncira-mono.svg': full('#000000', '#000000'),
  'design/logo/app-icon.svg': tile(0, 5.4),
  'web/static/icon.svg': tile(116, 6),
  'web/src/lib/ui/logo.ts': `// ${note}\nexport const LOGO = {\n  width: ${right + 3},\n  symbol: '${symbol}',\n  letters: '${word}',\n}\n`,
  // The parts by themselves, for the animation on the website.
  'design/logo/parts.json': `${JSON.stringify({ note, width: right + 3, symbol, ring: RING, parts: Object.fromEntries(Object.entries(PARTS).map(([k, v]) => [k, polygon(v)])), letters: letters.map((l) => l.path) }, null, 1)}\n`,
  'android/app/src/main/res/drawable/ic_logo.xml': vector(light.key),
  'android/app/src/main/res/drawable/ic_logo_mono.xml': vector('#FFFFFF'),
  'android/app/src/main/kotlin/org/kuncira/wallet/ui/LogoShape.kt': `// ${note}
package org.kuncira.wallet.ui

/** The logo on a grid of 64 by 64, with the letters to the right of the symbol. docs/logo.md explains the shape. */
object LogoShape {
    const val LEFT = ${AREA[0]}f
    const val TOP = ${AREA[0]}f
    const val RIGHT = ${right}f
    const val SIZE = ${AREA[1] - AREA[0]}f
    const val RING_X = ${RING.x}f
    const val RING_Y = ${RING.y}f
    const val RING_OUTER = ${RING.outer}f
    const val RING_INNER = ${RING.inner}f
    const val STEM = "${polygon(PARTS.stem)}"
    const val SHAFT = "${polygon(PARTS.shaft)}"
    const val LEG = "${polygon(PARTS.leg)}"
    const val SYMBOL = "${symbol}"

    /** One path for each letter of "uncira". */
    val LETTERS = listOf(
${letters.map((l) => `        "${l.path}",`).join('\n')}
    )
}
`,
}
const checking = process.argv.includes('--check')
for (const [name, text] of Object.entries(files)) {
  const file = new URL(name, root)
  if (!checking) { if (!problems.length) writeFileSync(file, text); continue }
  let current = ''
  try { current = readFileSync(file, 'utf8') } catch { /* reported below */ }
  need(current === text, `stale: ${name}, run node tools/gen-logo.mjs`)
}
for (const p of problems) console.error(`logo: ${p}`)
if (problems.length) process.exit(1)
console.log(`logo: ${checking ? 'exact and up to date' : 'written'} (${Object.keys(files).length} files, ${right + 3} by 64)`)
