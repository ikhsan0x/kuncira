import data from '../../shared/networks.json' with { type: 'json' }
import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const USDC = data.networks.find((n) => n.id === 'sui')!.tokens[0]!.address
const FRIEND = '0xf32c03001ec2709b246833b4aa8a94ee293b6220c39190cdb01e3bf9e4dffaa4'
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-sui-${name}.png`, fullPage: true })

test('sends SUI and USDC, wherever they are kept @both', async ({ page, traffic }) => {
  await importWallet(page)
  const { sui } = traffic
  sui.tokens.set(USDC, { name: 'USDC', symbol: 'USDC', decimals: 6 })
  const mine = await readAddress(page, 'sui') as string
  expect(mine).toMatch(/^0x[0-9a-f]{64}$/)
  sui.fund(mine, 1_000_000_000n)
  sui.fund(mine, 4_000_000_000n, undefined, true)
  sui.fund(mine, 25_000_000n, USDC)
  await reopen(page)
  await expect(page.getByText('US$ 40,00').first()).toBeVisible()

  await go(page, '#/send?sui/native')
  const [to, amount, next] = [page.getByLabel('Alamat penerima'), page.getByLabel('Jumlah'), page.getByRole('button', { name: 'Lanjut' })]
  await to.fill('0x70997970C51812dc3A010C7d01b50e0d17dc79C8')
  await expect(page.getByText('Ini alamat EVM')).toBeVisible()
  await to.fill(FRIEND)
  await amount.fill('2,5')
  await page.screenshot(shot('send'))
  await next.click()
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  await expect(review.getByText('Alamat ini belum pernah dipakai')).toBeVisible()
  await page.screenshot(shot('review'))
  await review.getByRole('button', { name: 'Kirim 2,5 SUI' }).click()
  await expect(page.getByRole('heading', { name: '2,5 SUI terkirim' })).toBeVisible({ timeout: 15_000 })
  expect(sui.balance(FRIEND)).toBe(2_500_000_000n)

  await go(page, `#/send?sui/${USDC}`)
  await to.fill(FRIEND)
  await amount.fill('10')
  await next.click()
  await review.getByRole('button', { name: 'Kirim 10 USDC' }).click()
  await expect(page.getByRole('heading', { name: '10 USDC terkirim' })).toBeVisible({ timeout: 15_000 })
  expect(sui.balance(FRIEND, USDC)).toBe(10_000_000n)
  await go(page, '#/history')
  await expect(page.getByText('Terkirim')).toHaveCount(2)
  await expect(page.getByText('Diterima')).toHaveCount(3)
})

test('adds a token of Sui by its long name', async ({ page, traffic }) => {
  await importWallet(page)
  const coin = `0x${'7'.repeat(64)}::mine::MINE`
  traffic.sui.tokens.set(coin, { name: 'My coin', symbol: 'MINE', decimals: 3 })
  traffic.sui.fund(await readAddress(page, 'sui') as string, 5000n, coin)
  await go(page, '#/add-token')
  await page.getByLabel('Jaringan').selectOption({ label: 'Sui' })
  await page.getByLabel('Alamat kontrak').fill(coin)
  await page.getByRole('button', { name: 'Cari token' }).click()
  await expect(page.getByText('My coin')).toBeVisible()
  await page.screenshot(shot('token'))
  await page.getByRole('button', { name: 'Tambahkan MINE' }).click()
  await expect(page.getByText('5 MINE')).toBeVisible()
})
