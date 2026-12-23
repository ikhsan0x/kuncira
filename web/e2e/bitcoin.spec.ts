import { TESTNET, addressAt } from '../src/lib/chain/bitcoin/coin.ts'
import { SIGNERS } from '../src/lib/vault/signers.ts'
import { mnemonicToSeedSync } from '@scure/bip39'
import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const FRIEND = 'bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcr'
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-bitcoin-${name}.png`, fullPage: true })

test('receives on new addresses and sends Bitcoin @both', async ({ page, traffic }) => {
  await importWallet(page)
  const node = traffic.bitcoin
  const first = await readAddress(page, 'bitcoin') as string
  expect(first).toMatch(/^bc1q[0-9a-z]{38}$/)
  await node.fund(first, 300_000n)
  await reopen(page)
  await expect(page.getByText('US$ 300,00').first()).toBeVisible()
  await expect.poll(() => readAddress(page, 'bitcoin')).not.toBe(first)
  const second = await readAddress(page, 'bitcoin') as string
  await go(page, '#/receive/bitcoin')
  await expect(page.getByText('Alamat ini berganti setelah dipakai')).toBeVisible()
  await page.screenshot(shot('receive'))
  await node.fund(second, 200_000n, false)
  await reopen(page)
  await go(page, '#/token/bitcoin/native')
  await expect(page.getByText('0,005 BTC')).toBeVisible()
  await expect(page.getByText('Diproses')).toHaveCount(1)
  // One address would not show the whole account.
  await expect(page.getByText('Buka di explorer')).toBeHidden()

  await go(page, '#/send?bitcoin/native')
  const to = page.getByLabel('Alamat penerima')
  await to.fill('0x70997970C51812dc3A010C7d01b50e0d17dc79C8')
  await expect(page.getByText('yang diawali bc1, 1, atau 3')).toBeVisible()
  await to.fill(FRIEND)
  // The second payment has not been recorded yet, so it cannot be spent.
  await page.getByLabel('Jumlah').fill('0,004')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByText('Di Bitcoin biasanya perlu paling lama 60 menit')).toBeVisible()
  await page.getByLabel('Jumlah').fill('0,0025')
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  const fees: string[] = []
  for (const speed of ['Hemat', 'Cepat', 'Normal']) {
    await page.getByRole('radio', { name: speed }).check()
    if (speed === 'Normal') await page.screenshot(shot('send'))
    await page.getByRole('button', { name: 'Lanjut' }).click()
    fees.push((await review.locator('dd', { hasText: /BTC, US/ }).textContent())!)
    if (speed !== 'Normal') await review.getByRole('button', { name: 'Ubah' }).click()
  }
  expect(new Set(fees).size).toBe(3)
  await expect(review.getByText('Anda belum pernah mengirim')).toBeVisible()
  await page.screenshot(shot('review'))
  await review.getByRole('button', { name: 'Kirim 0,0025 BTC' }).click()
  await expect(page.getByRole('heading', { name: 'Mengirim 0,0025 BTC' })).toBeVisible()
  await expect.poll(() => node.balance(FRIEND)).toBe(250_000n)
  await page.screenshot(shot('pending'))
  await node.mine()
  await reopen(page)
  await go(page, '#/history')
  await expect(page.getByText('Terkirim')).toHaveCount(1)
  await expect(page.getByText('Diterima')).toHaveCount(2)
  await page.screenshot(shot('history'))

  await go(page, '#/send?bitcoin/native')
  await to.fill(FRIEND)
  await page.getByRole('button', { name: 'Kirim semua' }).click()
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await review.getByRole('button', { name: /^Kirim .* BTC$/ }).click()
  await expect(page.getByRole('heading', { name: /Mengirim .* BTC/ })).toBeVisible()
  await reopen(page)
  await expect(page.getByText('Bitcoin', { exact: true })).toBeHidden()
})

test('shows the next Bitcoin address without a connection', async ({ page, traffic, context }) => {
  await importWallet(page)
  const first = await readAddress(page, 'bitcoin') as string
  await traffic.bitcoin.fund(first, 50_000n)
  await reopen(page)
  await expect.poll(() => readAddress(page, 'bitcoin')).not.toBe(first)
  const next = await readAddress(page, 'bitcoin')
  await context.setOffline(true)
  await reopen(page)
  expect(await readAddress(page, 'bitcoin')).toBe(next)
})

test('uses other addresses on Testnet4', async ({ page }) => {
  const { phrase } = await importWallet(page)
  await go(page, '#/settings')
  await page.getByLabel('Tampilkan jaringan uji').click()
  const mine = SIGNERS['bitcoin-testnet'].addresses(mnemonicToSeedSync(phrase), 1)[0]!
  expect(await readAddress(page, 'bitcoin-testnet4')).toBe(addressAt(TESTNET, mine, 0, 0))
})
