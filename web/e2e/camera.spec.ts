import { CAMERA, SCANNED, setNative } from './chains.ts'
import { expect, go, importWallet, reopen, test } from './wallet.ts'

test.use({ permissions: ['camera'], launchOptions: { executablePath: process.env.CHROMIUM_PATH, args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', `--use-file-for-fake-video-capture=${CAMERA}`] } })

test('reads a recipient from a QR code and stops the camera', async ({ page }) => {
  const { address } = await importWallet(page)
  await setNative('base', address, 10n ** 18n)
  await reopen(page)
  await go(page, '#/send')
  await page.getByRole('button', { name: 'Pindai kode QR' }).click()
  await expect(page.getByLabel('Alamat penerima')).toHaveValue(SCANNED)
  await expect(page.locator('video')).toHaveCount(0)
})
