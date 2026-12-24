// Serves a copy of the build, then replaces it with a "newer" one while the app is open.
import { createHash } from 'node:crypto'
import { cpSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { tmpdir } from 'node:os'
import { extname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'

const TYPES: Record<string, string> = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.woff2': 'font/woff2', '.webmanifest': 'application/manifest+json' }

test('installs a new version only when the user agrees', async ({ page }) => {
  const root = mkdtempSync(join(tmpdir(), 'kuncira-update-'))
  cpSync(fileURLToPath(new URL('../build', import.meta.url)), root, { recursive: true })
  const server = createServer((req, res) => {
    const path = req.url === '/' ? '/index.html' : req.url!.split('?')[0]!
    try { res.writeHead(200, { 'content-type': TYPES[extname(path)] ?? 'text/plain' }).end(readFileSync(join(root, path))) } catch { res.writeHead(404).end() }
  })
  await new Promise<void>((r) => server.listen(0, '127.0.0.1', r))
  await page.goto(`http://127.0.0.1:${(server.address() as AddressInfo).port}/`)
  const version = (await page.getByText(/versi 0\.1\.0/).textContent())!.match(/0\.1\.0(-preview)?\+\w+/)![0]
  await page.evaluate(() => navigator.serviceWorker.ready)
  await page.reload()
  await expect.poll(() => page.evaluate(() => !!navigator.serviceWorker.controller)).toBe(true)
  await expect(page.getByText('siap dipasang')).toBeHidden()

  const files = readdirSync(root, { recursive: true, encoding: 'utf8' }).filter((f) => /\.(js|html)$/.test(f))
  for (const f of files) writeFileSync(join(root, f), readFileSync(join(root, f), 'utf8').replaceAll(version, '9.9.9+next'))
  // The content security policy only allows the exact inline script it was built with, so sign the changed one.
  const page9 = readFileSync(join(root, 'index.html'), 'utf8')
  const hash = createHash('sha256').update(page9.match(/<script>([\s\S]*?)<\/script>/)![1]!).digest('base64')
  writeFileSync(join(root, 'index.html'), page9.replace(/(script-src 'self' 'sha256-)[^']+/, `$1${hash}`))
  await page.evaluate(async () => { await (await navigator.serviceWorker.getRegistration())!.update() })
  await expect(page.getByText('Versi baru Kuncira siap dipasang')).toBeVisible()
  await page.reload()
  await expect(page.getByText(`versi ${version}`)).toBeVisible() // still the old one, because nobody agreed yet
  await page.getByRole('button', { name: 'Pasang sekarang' }).click()
  await expect(page.getByText('versi 9.9.9+next')).toBeVisible()
  await expect(page.getByText('siap dipasang')).toBeHidden()
  server.close()
})
