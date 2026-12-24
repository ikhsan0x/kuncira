import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const FRIEND = 'DH5yaieqoZN36fDVciNyRueRGvGLR3mr7L'
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-dogecoin-${name}.png`, fullPage: true })

test('receives and sends Dogecoin on one address @both', async ({ page, traffic }) => {
  await importWallet(page)
  const node = traffic.dogecoin
  const mine = await readAddress(page, 'dogecoin') as string
  expect(mine).toMatch(/^D[0-9A-Za-z]{33}$/)
  await node.fund(mine, 100_000_000_000n)
  await node.fund(mine, 1_000_000n) // advertising
  await reopen(page)
  await expect(page.getByText('US$ 50,00').first()).toBeVisible()
  // The address stays the same, unlike on Bitcoin.
  expect(await readAddress(page, 'dogecoin')).toBe(mine)
  await go(page, '#/receive/dogecoin')
  await expect(page.getByText('Alamat ini berganti setelah dipakai')).toBeHidden()
  await page.screenshot(shot('receive'))

  await go(page, '#/send?dogecoin/native')
  await page.getByLabel('Alamat penerima').fill('LM2WMpR1Rp6j3Sa59cMXMs1SPzj9eXpGc1')
  await expect(page.getByText('yang diawali D, A, atau 9')).toBeVisible()
  await page.getByLabel('Alamat penerima').fill(FRIEND)
  await page.getByLabel('Jumlah').fill('250')
  await page.screenshot(shot('send'))
  await page.getByRole('button', { name: 'Lanjut' }).click()
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  await expect(review.getByText('Anda belum pernah mengirim')).toBeVisible()
  await expect(review.getByText('0,03164 DOGE', { exact: false }).first()).toBeVisible() // 226 bytes at 14,000 koinu
  await page.screenshot(shot('review'))
  await review.getByRole('button', { name: 'Kirim 250 DOGE' }).click()
  // The payment arrives a moment before the app opens its page.
  await expect(page.getByRole('heading', { name: 'Mengirim 250 DOGE' })).toBeVisible()
  await expect.poll(() => node.balance(FRIEND)).toBe(25_000_000_000n)
  await node.mine()
  await reopen(page)
  await go(page, '#/history')
  await expect(page.getByText('Terkirim')).toHaveCount(1)
  await expect(page.getByText('Diterima')).toHaveCount(1)
  // What was seen once stays, and is not asked for again.
  await reopen(page)
  await go(page, '#/history')
  await expect(page.getByText('Terkirim')).toHaveCount(1)
})
