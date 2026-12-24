import { type AppSession, createPairing, JabatError, RpcError } from '@jabat/core'
import { createNonce, verifySignIn } from '@jabat/core/sign-in'
import { type Relay, startRelay } from '@jabat/relay'
import type { Page } from '@playwright/test'
import { encodeFunctionData, erc20Abi, type Hex, recoverMessageAddress, stringToHex } from 'viem'
import { generatePrivateKey, privateKeyToAddress } from 'viem/accounts'
import data from '../../shared/networks.json' with { type: 'json' }
import { nativeBalance, placeToken, rpc, setNative, setToken, tokenBalance } from './chains.ts'
import { expect, go, importWallet, reopen, test, unlock } from './wallet.ts'

const ETH = 10n ** 18n
const BASE = 'eip155:8453'
const usdc = data.networks.find((n) => n.id === 'base')!.tokens.find((t) => t.symbol === 'USDC')!.address as Hex
const TOKO = { name: 'Toko Kopi', url: 'https://toko.example/bayar' }
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-apps-${name}.png`, animations: 'disabled' as const })
const stranger = () => privateKeyToAddress(generatePrivateKey())
const ask = <T = unknown>(session: AppSession, method: string, params: unknown, timeoutMs = 25_000) => session.request({ chainId: BASE, method, params }, { timeoutMs }) as Promise<T>
/** What an app gets when its request fails. */
const refusal = (request: Promise<unknown>) => request.then(() => 'approved', (e: unknown) => (e instanceof RpcError ? e.code : e instanceof JabatError ? e.code : e))

let relay: Relay
test.beforeAll(async () => { relay = await startRelay({ port: 0 }) })
test.afterAll(() => relay.close())
const sheet = (page: Page) => page.getByRole('dialog')

type Options = Partial<Omit<Parameters<typeof createPairing>[0], 'relayUrl'>>
/** An app shows its link, and the user pastes it. */
async function offer(page: Page, options: Options = {}) {
  const pairing = await createPairing({ metadata: TOKO, chains: [BASE], ...options, relayUrl: relay.url })
  await go(page, '#/apps/connect')
  await page.getByLabel('Tautan sambungan').fill(pairing.uri)
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByRole('heading', { name: /ingin tersambung/ })).toBeVisible()
  return pairing
}
async function connect(page: Page, options: Options = {}): Promise<AppSession> {
  const pairing = await offer(page, options)
  await page.getByRole('button', { name: 'Sambungkan' }).click()
  const session = await pairing.approval
  await expect(page).toHaveURL(/#\/apps$/)
  return session
}

test('connects an app, logs in and signs a message @both', async ({ page }) => {
  const { address } = await importWallet(page)
  const nonce = createNonce()
  await go(page, '#/apps')
  await expect(page.getByText('Belum ada aplikasi yang tersambung')).toBeVisible()
  const pairing = await offer(page, { chains: [BASE, 'eip155:1', 'eip155:5'], signIn: { domain: 'toko.example', uri: TOKO.url, nonce, issuedAt: new Date().toISOString(), statement: 'Masuk ke Toko Kopi' } })
  await expect(page.getByText('mengaku dari toko.example')).toBeVisible()
  await expect(page.getByText('Anda juga langsung masuk ke toko.example')).toBeVisible()
  const login = await page.getByTestId('message').innerText()
  expect(login).toContain(`toko.example wants you to sign in with your Ethereum account:\n${address}\n\nMasuk ke Toko Kopi`)
  await expect(page.getByText('Base dan Ethereum')).toBeVisible()
  await expect(page.getByText('1 jaringan lain yang diminta')).toBeVisible()
  await expect(page.locator('[data-address]')).toHaveAttribute('data-address', address)
  await page.screenshot(shot('offer'))
  await page.getByRole('button', { name: 'Sambungkan' }).click()
  const session = await pairing.approval
  expect(session.accounts).toEqual([`${BASE}:${address}`, `eip155:1:${address}`])
  expect(session.signIn!.message).toBe(login)
  expect(await verifySignIn({ ...session.signIn!, domain: 'toko.example', nonce })).toMatchObject({ account: `${BASE}:${address}` })
  await expect(page.getByText('Toko Kopi')).toBeVisible()
  await page.screenshot(shot('list'))

  const text = 'Pesanan 17\nDua kopi susu, satu roti \u202Ebakar'
  const signature = ask<Hex>(session, 'personal_sign', [stringToHex(text), address])
  await expect(sheet(page).getByRole('heading', { name: 'Toko Kopi meminta tanda tangan' })).toBeVisible()
  await expect(sheet(page).getByTestId('message')).toContainText('satu roti ⟨U+202E⟩bakar')
  await page.screenshot(shot('message'))
  await sheet(page).getByRole('button', { name: 'Tanda tangani' }).click()
  expect(await recoverMessageAddress({ message: text, signature: await signature })).toBe(address)
  await expect(sheet(page)).toBeHidden()

  const second = refusal(ask(session, 'personal_sign', [stringToHex('Lagi'), address]))
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await second).toBe(4001)
  const third = refusal(ask(session, 'personal_sign', [stringToHex('Lagi'), address]))
  await expect(sheet(page)).toBeVisible()
  await page.keyboard.press('Escape')
  expect(await third).toBe(4001)
  session.close()
})

test('sends what an app asks for, after the usual check @both', async ({ page }) => {
  const { address } = await importWallet(page)
  const friend = stranger()
  await setNative('base', address, ETH)
  await setToken('base', usdc, address, 50_000_000n)
  const session = await connect(page)

  // What the app says about fees and counters is ignored.
  const paid = ask<Hex>(session, 'eth_sendTransaction', [{ from: address, to: friend, value: `0x${(ETH / 20n).toString(16)}`, gas: '0xffffff', nonce: '0x99', maxFeePerGas: '0xffffffffffff' }])
  await expect(sheet(page).getByRole('heading', { name: 'Toko Kopi meminta kiriman' })).toBeVisible()
  await expect(sheet(page).getByTestId('review-amount')).toHaveText('0,05 ETH')
  await expect(sheet(page).locator('[data-address]')).toHaveAttribute('data-address', friend)
  await expect(sheet(page).getByText('Anda belum pernah mengirim ke alamat ini')).toBeVisible()
  await page.screenshot(shot('payment'))
  expect(await nativeBalance('base', friend)).toBe(0n)
  await sheet(page).getByRole('button', { name: 'Kirim 0,05 ETH' }).click()
  const hash = await paid
  await expect(page).toHaveURL(new RegExp(`#/tx/base/${hash}$`))
  await expect(page.getByRole('heading', { name: '0,05 ETH terkirim' })).toBeVisible()
  expect(await nativeBalance('base', friend)).toBe(ETH / 20n)
  expect(await rpc<{ nonce: Hex }>('base', 'eth_getTransactionByHash', [hash])).toMatchObject({ nonce: '0x0' })

  const token = ask<Hex>(session, 'eth_sendTransaction', [{ from: address, to: usdc, data: encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [friend, 12_500_000n] }) }])
  await expect(sheet(page).getByTestId('review-amount')).toHaveText('12,5 USDC')
  await sheet(page).getByRole('button', { name: 'Kirim 12,5 USDC' }).click()
  await token
  await expect(page.getByRole('heading', { name: '12,5 USDC terkirim' })).toBeVisible()
  expect(await tokenBalance('base', usdc, friend)).toBe(12_500_000n)

  // Nothing cannot be sent, and more than there is cannot either.
  const none = refusal(ask(session, 'eth_sendTransaction', [{ from: address, to: friend }]))
  await expect(sheet(page).getByText('Jumlah harus lebih dari 0')).toBeVisible()
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await none).toBe(4001)
  const much = refusal(ask(session, 'eth_sendTransaction', [{ from: address, to: friend, value: `0x${(5n * ETH).toString(16)}` }]))
  await expect(sheet(page).getByText(/Saldo Anda hanya/)).toBeVisible()
  await expect(sheet(page).getByRole('button', { name: /^Kirim/ })).toHaveCount(0)
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await much).toBe(4001)
  session.close()
})

test('refuses what could empty the wallet', async ({ page }) => {
  const { address } = await importWallet(page)
  await setNative('base', address, ETH)
  await setToken('base', usdc, address, 50_000_000n)
  const session = await connect(page)
  const thief = stranger()
  const call = (functionName: 'approve' | 'transfer', args: [Hex, bigint]) => encodeFunctionData({ abi: erc20Abi, functionName, args })

  const approve = refusal(ask(session, 'eth_sendTransaction', [{ from: address, to: usdc, data: call('approve', [thief, 2n ** 256n - 1n]) }]))
  await expect(sheet(page).getByRole('heading', { name: 'Kuncira belum bisa melakukan ini' })).toBeVisible()
  await expect(sheet(page).getByRole('button', { name: /Kirim|Tanda tangani/ })).toHaveCount(0)
  await page.screenshot(shot('unsupported'))
  await sheet(page).getByRole('button', { name: 'Tutup' }).click()
  expect(await approve).toBe(4200)

  // These never reach the user.
  expect(await refusal(ask(session, 'eth_sign', [address, `0x${'11'.repeat(32)}`]))).toBe(4200)
  expect(await refusal(ask(session, 'personal_sign', ['0x00', thief]))).toBe(4100)
  await expect(sheet(page)).toBeHidden()

  // A login to another website is what an impostor asks for.
  const login = refusal(ask(session, 'personal_sign', [stringToHex(`bank.example wants you to sign in with your Ethereum account:\n${address}\n\nURI: https://bank.example\nVersion: 1\nChain ID: 8453\nNonce: 12345678\nIssued At: 2026-12-24T00:00:00.000Z`), address]))
  await expect(sheet(page).getByText('meminta Anda masuk ke bank.example')).toBeVisible()
  await expect(sheet(page).getByRole('button', { name: 'Tanda tangani' })).toHaveCount(0)
  await page.screenshot(shot('impostor'))
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await login).toBe(4001)

  // A token with the name of an official coin.
  const fake = stranger()
  await placeToken('base', fake, 'USDC', 'USD Coin', 6)
  await setToken('base', fake, address, 9_000_000n)
  const copy = refusal(ask(session, 'eth_sendTransaction', [{ from: address, to: fake, data: call('transfer', [thief, 1_000_000n]) }]))
  await expect(sheet(page).getByText('Nama token ini sama dengan koin resmi')).toBeVisible()
  await expect(sheet(page).getByRole('button', { name: /^Kirim/ })).toHaveCount(0)
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await copy).toBe(4001)

  // A token that Kuncira does not know can be sent, with a warning.
  const points = stranger()
  await placeToken('base', points, 'POIN', 'Poin Kopi', 2)
  await setToken('base', points, address, 900n)
  const poin = ask(session, 'eth_sendTransaction', [{ from: address, to: points, data: call('transfer', [thief, 250n]) }])
  await expect(sheet(page).getByText('Token ini tidak ada di daftar Kuncira')).toBeVisible()
  await sheet(page).getByRole('button', { name: 'Kirim 2,5 POIN' }).click()
  await poin
  expect(await tokenBalance('base', points, thief)).toBe(250n)
  session.close()
})

test('refuses an app that wants a login to another website', async ({ page }) => {
  await importWallet(page)
  const pairing = await offer(page, { signIn: { domain: 'bank.example', uri: 'https://bank.example', nonce: createNonce(), issuedAt: new Date().toISOString() } })
  await expect(page.getByText('meminta Anda masuk ke bank.example')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Sambungkan' })).toHaveCount(0)
  await page.getByRole('button', { name: 'Tolak' }).click()
  await expect(pairing.approval).rejects.toMatchObject({ code: 'rejected' })

  // Leaving the page declines as well.
  const second = await offer(page)
  await go(page, '#/history')
  await expect(second.approval).rejects.toMatchObject({ code: 'rejected' })
  const third = await offer(page, { chains: ['eip155:5'] })
  await expect(page.getByText('memakai jaringan yang tidak ada di Kuncira')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Sambungkan' })).toHaveCount(0)
  third.cancel()
  await expect(page.getByLabel('Tautan sambungan')).toBeVisible()

  await page.getByLabel('Tautan sambungan').fill('https://toko.example')
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByText('Ini bukan tautan sambungan')).toBeVisible()
  await page.getByLabel('Tautan sambungan').fill(third.uri)
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByText('Tautan ini sudah tidak berlaku')).toBeVisible()
})

test('keeps requests waiting while it is locked', async ({ page }) => {
  const { address } = await importWallet(page)
  const session = await connect(page)
  // The one on the screen counts as declined.
  const seen = refusal(ask(session, 'personal_sign', [stringToHex('Satu'), address]))
  await expect(sheet(page)).toBeVisible()
  await page.reload()
  const missed = ask<Hex>(session, 'personal_sign', [stringToHex('Dua'), address])
  await page.waitForTimeout(500)
  await expect(sheet(page)).toBeHidden()
  await unlock(page)
  await expect(sheet(page).getByTestId('message')).toHaveText('Dua')
  await sheet(page).getByRole('button', { name: 'Tanda tangani' }).click()
  expect(await recoverMessageAddress({ message: 'Dua', signature: await missed })).toBe(address)

  await reopen(page)
  await go(page, '#/apps')
  await expect(page.getByText('Toko Kopi')).toBeVisible()
  // Either side can end it.
  const over = new Promise<void>((resolve) => session.onDisconnect(() => resolve()))
  await page.getByRole('button', { name: 'Putuskan Toko Kopi' }).click()
  await over
  await expect(page.getByText('Belum ada aplikasi yang tersambung')).toBeVisible()
  const next = await connect(page)
  await expect(page.getByText('Toko Kopi')).toBeVisible()
  await next.disconnect()
  await expect(page.getByText('Belum ada aplikasi yang tersambung')).toBeVisible()
  void seen
})

test('is not flooded, and uses the account that was shared', async ({ page }) => {
  const { address } = await importWallet(page)
  await setNative('base', address, ETH)
  const session = await connect(page)
  const first = refusal(ask(session, 'personal_sign', [stringToHex('Satu'), address]))
  await expect(sheet(page)).toBeVisible()
  expect(await refusal(ask(session, 'personal_sign', [stringToHex('Dua'), address]))).toBe(-32005)
  // An app that keeps asking can be ended from the sheet.
  await sheet(page).getByRole('button', { name: 'Putuskan Toko Kopi' }).click()
  expect(await first).not.toBe('approved')
  await expect(sheet(page)).toBeHidden()

  const next = await connect(page)
  await go(page, '#/accounts')
  await page.getByRole('button', { name: 'Tambah akun' }).click()
  await expect(page.getByText('Akun 2', { exact: true })).toBeVisible()
  const friend = stranger()
  const paid = ask(next, 'eth_sendTransaction', [{ from: address, to: friend, value: '0x1' }])
  await expect(sheet(page).getByText('Aplikasi ini tersambung ke Utama')).toBeVisible()
  await sheet(page).getByRole('button', { name: 'Buka Utama' }).click()
  await sheet(page).getByRole('button', { name: /^Kirim 0,0+1 ETH/ }).click()
  await paid
  expect(await nativeBalance('base', friend)).toBe(1n)

  // A network that was switched off later is out of reach as well.
  await go(page, '#/settings/networks')
  await page.getByRole('switch', { name: 'Base', exact: true }).uncheck()
  expect(await refusal(ask(next, 'eth_sendTransaction', [{ from: address, to: friend, value: '0x1' }]))).toBe(4100)
  next.close()
})
