// Draws the app icons from the key mark. Set CHROMIUM_PATH to use a browser that is already installed.
import { chromium } from '@playwright/test'
import { keyBlade } from '../src/lib/account-key.ts'

const key = `<path fill-rule="evenodd" d="M18.5 0.5a18 18 0 100 36a18 18 0 000-36zM11.500 13.500a5 5 0 110 10a5 5 0 010-10z"/><path d="${keyBlade('0x303B1604E4Adbf19440609112C0A3E877C619806')}"/>`
const icon = (scale) => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" width="100%" height="100%"><rect width="100" height="100" fill="#0E4B3A"/><g fill="#C79A3B" transform="translate(50 50) rotate(-45) scale(${scale}) translate(-58.500 -18.500)">${key}</g></svg>`
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH })
for (const [name, size, scale] of [['icon-192', 192, 0.86], ['icon-512', 512, 0.86], ['icon-maskable-512', 512, 0.62], ['apple-touch-icon', 180, 0.8]]) {
  const page = await browser.newPage({ viewport: { width: size, height: size } })
  await page.setContent(`<body style="margin:0">${icon(scale)}`)
  await page.screenshot({ path: new URL(`../static/${name}.png`, import.meta.url).pathname })
  await page.close()
}
await browser.close()
