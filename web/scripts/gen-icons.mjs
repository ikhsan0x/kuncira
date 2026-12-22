// Draws the PNG icons of the web app from the logo. Run it after tools/gen-logo.mjs. Set CHROMIUM_PATH to use a browser that is already installed.
import { readFileSync } from 'node:fs'
import { chromium } from '@playwright/test'
import { LOGO } from '../src/lib/ui/logo.ts'

const { band, key } = JSON.parse(readFileSync(new URL('../../design/tokens.json', import.meta.url), 'utf8')).color.light
// Pixels for each unit of the logo's grid, so that straight edges fall between two pixels. A maskable icon may be cut to a
// circle of 80 percent, so its symbol is smaller.
const SIZES = [['icon-192', 192, 2.25], ['icon-512', 512, 6], ['icon-maskable-512', 512, 5], ['apple-touch-icon', 180, 2]]
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH })
for (const [name, size, scale] of SIZES) {
  const page = await browser.newPage({ viewport: { width: size, height: size } })
  const box = size / scale
  await page.setContent(`<body style="margin:0"><svg width="${size}" height="${size}" viewBox="${32 - box / 2} ${32 - box / 2} ${box} ${box}" style="display:block;background:${band}"><path fill="${key}" d="${LOGO.symbol}"/></svg>`)
  await page.screenshot({ path: new URL(`../static/${name}.png`, import.meta.url).pathname })
  await page.close()
}
await browser.close()
