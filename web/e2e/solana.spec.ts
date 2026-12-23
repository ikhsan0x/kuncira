import { tokenAccount, TOKEN } from '../src/lib/chain/solana/address.ts'
import { USDC } from './solana.ts'
import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const FRIEND = 'BLeUXTx9thHGT7VJUtF9vHEmfMDgW1nnKZ9UVer2CoLX'
const SOL = 1_000_000_000n
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-solana-${name}.png`, fullPage: true })
const box = (owner: string) => tokenAccount(owner, USDC, TOKEN)

test('sends USDC and SOL on Solana @both', async ({ page, traffic }) => {
  const { address: evm } = await importWallet(page)
  const me = await readAddress(page, 'solana')
  expect(me).toMatch(/^[1-9A-HJ-NP-Za-km-z]{32,44}$/)
  const node = traffic.solana
  node.fund(me, SOL)
  node.setToken(box(me), USDC, me, 250_000_000n)
  await reopen(page)
  await expect(page.getByText('US$ 450,00').first()).toBeVisible() // 1 × 200 + 250 × 1

  await go(page, `#/send?solana/${USDC}`)
  const to = page.getByLabel('Alamat penerima')
  await to.fill(evm)
  await expect(page.getByText('Ini alamat EVM. Koin di Solana hanya bisa dikirim ke alamat Solana.')).toBeVisible()
  await to.fill(FRIEND.slice(0, -2)) // one missing letter can still make a valid address
  await expect(page.getByText('Panjang alamat ini salah')).toBeVisible()
  await to.fill(FRIEND)
  await page.getByLabel('Jumlah').fill('100')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  const review = page.getByRole('region', { name: 'Periksa dulu' })
  await expect(review.getByText('Alamat ini belum pernah dipakai')).toBeVisible()
  await expect(review.getByText('Penerima belum punya rekening USDC')).toBeVisible()
  await expect(review.getByText('Anda belum pernah mengirim')).toBeHidden()
  await expect(review.getByText(/0,00076\d* SOL, US\$ 0,15/)).toBeVisible()
  await page.screenshot(shot('review'))
  // The review took longer than a block reference lives. The app takes a new one by itself.
  node.forget()
  await review.getByRole('button', { name: 'Kirim 100 USDC' }).click()
  await expect(page.getByRole('heading', { name: '100 USDC terkirim' })).toBeVisible()
  await page.screenshot(shot('sent'))
  expect(node.tokens(box(FRIEND))).toBe(100_000_000n)

  await go(page, '#/send?solana/native')
  await to.fill(FRIEND)
  await page.getByLabel('Jumlah').fill('0,0001')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByText('harus menerima paling sedikit 0,0003296 SOL')).toBeVisible()
  await to.fill(box(FRIEND))
  await page.getByLabel('Jumlah').fill('0,1')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByText('milik sebuah program')).toBeVisible()
  await to.fill(FRIEND)
  await page.getByRole('button', { name: 'Kirim semua' }).click()
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await review.getByRole('button', { name: /^Kirim .* SOL$/ }).click()
  await expect(page.getByRole('heading', { name: /SOL terkirim/ })).toBeVisible()
  expect(node.balance(me)).toBe(0n)
})

test('remembers the history that servers forget', async ({ page, traffic }) => {
  await importWallet(page)
  const me = await readAddress(page, 'solana')
  traffic.solana.fund(me, SOL)
  await reopen(page)
  await go(page, '#/send?solana/native')
  await page.getByLabel('Alamat penerima').fill(FRIEND)
  await page.getByLabel('Jumlah').fill('0,25')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await page.getByRole('button', { name: 'Kirim 0,25 SOL' }).click()
  await expect(page.getByRole('heading', { name: '0,25 SOL terkirim' })).toBeVisible()
  // Another payment, which this device did not send itself.
  const [signature, kept] = [...traffic.solana.kept][0]!
  traffic.solana.kept.set('5'.repeat(64), { ...kept, slot: kept.slot + 1, steps: kept.steps.map((s) => (s.data.length === 12 ? { ...s, accounts: [FRIEND, me] } : s)) })
  await reopen(page)
  await go(page, '#/history')
  await expect(page.getByText('+0,25 SOL')).toBeVisible()
  await expect(page.getByText('Server gratis Solana hanya menyimpan transaksi beberapa hari terakhir')).toBeVisible()
  await page.screenshot(shot('history'))
  traffic.solana.kept.clear()
  expect(signature).toBeTruthy()
  await reopen(page)
  await go(page, '#/history')
  await expect(page.getByText('+0,25 SOL')).toBeVisible()
  await expect(page.getByText('−0,25 SOL')).toBeVisible()
})
