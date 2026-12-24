import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const FRIEND = 'LM2WMpR1Rp6j3Sa59cMXMs1SPzj9eXpGc1'
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-litecoin-${name}.png`, fullPage: true })

test('sends Litecoin that came from its private side', async ({ page, traffic }) => {
  await importWallet(page)
  const node = traffic.litecoin
  const first = await readAddress(page, 'litecoin') as string
  expect(first).toMatch(/^ltc1q[0-9a-z]{38}$/)
  await node.fund(first, 50_000_000n, true, 'private')
  await reopen(page)
  await expect(page.getByText('US$ 40,00').first()).toBeVisible()
  await go(page, '#/receive/litecoin')
  await expect(page.getByText('Alamat ini berganti setelah dipakai')).toBeVisible()
  await page.screenshot(shot('receive'))

  await go(page, '#/send?litecoin/native')
  const to = page.getByLabel('Alamat penerima')
  await to.fill('3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy')
  await expect(page.getByText('yang diawali ltc1, L, atau M')).toBeVisible()
  await to.fill(FRIEND)
  await page.getByLabel('Jumlah').fill('0,00001')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByText('Kiriman di Litecoin paling sedikit 0,0000546 LTC')).toBeVisible()
  await page.getByLabel('Jumlah').fill('0,2')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  // Six blocks have to follow a payment from the private side.
  await expect(page.getByText('Di Litecoin biasanya perlu paling lama 15 menit')).toBeVisible()
  await page.screenshot(shot('send'))
  await node.mine(5)
  await reopen(page)
  await go(page, '#/send?litecoin/native')
  await to.fill(FRIEND)
  await page.getByLabel('Jumlah').fill('0,2')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  await expect(review.getByText('Anda belum pernah mengirim')).toBeVisible()
  await page.screenshot(shot('review'))
  await review.getByRole('button', { name: 'Kirim 0,2 LTC' }).click()
  // The payment arrives a moment before the app opens its page.
  await expect(page.getByRole('heading', { name: 'Mengirim 0,2 LTC' })).toBeVisible()
  await expect.poll(() => node.balance(FRIEND)).toBe(20_000_000n)
  await node.mine()
  await reopen(page)
  await go(page, '#/history')
  await expect(page.getByText('Terkirim')).toHaveCount(1)
  await expect(page.getByText('Diterima')).toHaveCount(1)
})

test('keeps working when the first Litecoin server is down', async ({ page, traffic, context }) => {
  await importWallet(page)
  await traffic.litecoin.fund(await readAddress(page, 'litecoin') as string, 10_000_000n)
  await context.route('https://litecoinspace.org/**', (route) => route.abort())
  await reopen(page)
  await expect(page.getByText('US$ 8,00').first()).toBeVisible()
  expect([...traffic.hosts]).toContain('litecoinblockexplorer.net')
})
