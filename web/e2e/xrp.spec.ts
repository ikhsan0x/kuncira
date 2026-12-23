import vectors from '../../shared/test-vectors/xrp.json' with { type: 'json' }
import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-xrp-${name}.png`, fullPage: true })

test('opens an account and sends XRP to an exchange @both', async ({ page, traffic }) => {
  await importWallet(page)
  const { xrp } = traffic
  const mine = await readAddress(page, 'xrp') as string
  expect(mine).toMatch(/^r[0-9A-Za-z]{24,34}$/)
  await go(page, '#/receive/xrp')
  await expect(page.getByText('Kiriman pertama ke alamat ini paling sedikit 1 XRP')).toBeVisible()
  await page.screenshot(shot('receive'))
  await xrp.fund(mine, 100_000_000n)
  await reopen(page)
  await expect(page.getByText('US$ 200,00').first()).toBeVisible()
  await go(page, '#/token/xrp/native')
  await expect(page.getByText('XRP Ledger menahan 1 XRP selama akun ini ada')).toBeVisible()
  await page.screenshot(shot('coin'))

  const exchange = await xrp.exchange()
  await go(page, '#/send?xrp/native')
  const [to, amount, tag, next] = [page.getByLabel('Alamat penerima'), page.getByLabel('Jumlah'), page.getByLabel('Destination tag'), page.getByRole('button', { name: 'Lanjut' })]
  await to.fill(exchange)
  await amount.fill('99,5')
  await next.click()
  await expect(page.getByText('XRP Ledger menahan 1 XRP di akun Anda')).toBeVisible()
  await amount.fill('20,5')
  await next.click()
  await expect(page.getByText('Pemilik alamat ini mewajibkan destination tag')).toBeVisible()
  await tag.fill('4294967296')
  await expect(page.getByText('Destination tag adalah angka')).toBeVisible()
  await expect(next).toBeDisabled()
  await tag.fill('109722468')
  await page.screenshot(shot('send'))
  await next.click()
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  await expect(review.getByText('109722468')).toBeVisible()
  await page.screenshot(shot('review'))
  await review.getByRole('button', { name: 'Kirim 20,5 XRP' }).click()
  await expect(page.getByRole('heading', { name: 'Mengirim 20,5 XRP' })).toBeVisible()
  await xrp.close()
  await expect(page.getByRole('heading', { name: '20,5 XRP terkirim' })).toBeVisible({ timeout: 15_000 })
  await expect(page.getByText('109722468')).toBeVisible()
  expect(await xrp.balance(exchange)).toBe(70_500_000n)
})

test('takes the destination tag out of a long address', async ({ page, traffic }) => {
  await importWallet(page)
  await traffic.xrp.fund(await readAddress(page, 'xrp') as string, 100_000_000n)
  await reopen(page)
  await go(page, '#/send?xrp/native')
  const { input, address } = vectors.addresses.accept[4]!
  await page.getByLabel('Alamat penerima').fill(input)
  await expect(page.getByLabel('Destination tag')).toHaveValue('4294967295')
  await page.getByLabel('Jumlah').fill('5')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  await expect(review.getByText('Alamat ini belum punya akun di XRP Ledger')).toBeVisible()
  await expect(review.locator('[data-address]').first()).toHaveAttribute('data-address', address)
})
