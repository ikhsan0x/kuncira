import vectors from '../../shared/test-vectors/ton.json' with { type: 'json' }
import { accountOf } from '../src/lib/chain/ton/address.ts'
import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const TON = 1_000_000_000n
const FRIEND = vectors.addresses.accept[0]!.address
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-ton-${name}.png`, fullPage: true })

test('sends USDT and TON with a memo @both', async ({ page, traffic }) => {
  await importWallet(page)
  const me = await readAddress(page, 'ton') as string
  expect(me).toMatch(/^UQ[\w-]{46}$/)
  const node = traffic.ton
  await node.fund(me, 5n * TON)
  await node.setTokens(me, 250_000_000n)
  node.exchanges.add(accountOf(FRIEND))
  await reopen(page)
  await expect(page.getByText('US$ 260,00').first()).toBeVisible() // 5 × 2 + 250 × 1

  await go(page, '#/send?ton/EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs')
  const to = page.getByLabel('Alamat penerima')
  await to.fill('TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t')
  await expect(page.getByText('Ini alamat TRON. Koin di TON hanya bisa dikirim ke alamat TON, yang diawali UQ atau EQ.')).toBeVisible()
  await to.fill(FRIEND)
  await page.getByLabel('Jumlah').fill('100')
  await expect(page.getByText('Kalau mengirim ke bursa, isi memo')).toBeVisible()
  await page.getByRole('button', { name: 'Lanjut' }).click()
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  await expect(review.getByText('Tanpa memo, koin Anda bisa hilang')).toBeVisible()
  await review.getByRole('button', { name: 'Ubah' }).click()
  const memo = page.getByLabel('Memo')
  await memo.fill('7'.repeat(121))
  await expect(page.getByText('Memo ini terlalu panjang')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Lanjut' })).toBeDisabled()
  await memo.fill('104882137')
  await page.screenshot(shot('send'))
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(review.getByText('104882137')).toBeVisible()
  await expect(review.getByText('Sisa TON kembali ke wallet Anda')).toBeVisible()
  await expect(review.getByText('Tanpa memo')).toBeHidden()
  await expect(review.getByText('0,06 TON, US$ 0,12')).toBeVisible()
  await page.screenshot(shot('review'))
  await review.getByRole('button', { name: 'Kirim 100 USDT' }).click()
  await expect(page.getByRole('heading', { name: '100 USDT terkirim' })).toBeVisible({ timeout: 20_000 })
  await expect(page.getByText('104882137')).toBeVisible()
  await page.screenshot(shot('sent'))
  expect(await node.tokens(FRIEND)).toBe(100_000_000n)

  await go(page, '#/send?ton/native')
  await to.fill(FRIEND.replace(/^U/, 'E'))
  await expect(page.getByText('Ada huruf yang salah')).toBeVisible()
  await to.fill(FRIEND)
  await memo.fill('sisa')
  await page.getByRole('button', { name: 'Kirim semua' }).click()
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await review.getByRole('button', { name: /^Kirim .* TON$/ }).click()
  await expect(page.getByRole('heading', { name: /TON terkirim/ })).toBeVisible({ timeout: 20_000 })
  expect(await node.balance(me)).toBeLessThan(TON / 100n)
  await go(page, '#/history')
  await expect(page.getByText('Terkirim')).toHaveCount(2)
})

test('explains the phrases of other TON wallets', async ({ page }) => {
  await page.goto('/')
  await page.getByRole('button', { name: 'Pakai seed phrase yang ada' }).click()
  await page.getByLabel('Seed phrase').fill(vectors.foreign.accept[0]!)
  await expect(page.getByText('Ini seed phrase khusus wallet TON, seperti Tonkeeper')).toBeVisible()
})
