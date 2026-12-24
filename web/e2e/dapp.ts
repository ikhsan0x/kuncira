// An app for the tests, which connects to Kuncira through a relay on this computer.
import { type AppSession, createPairing, JabatError, RpcError } from '@jabat/core'
import { type Relay, startRelay } from '@jabat/relay'
import type { Page } from '@playwright/test'
import type { Hex } from 'viem'
import { generatePrivateKey, privateKeyToAddress } from 'viem/accounts'
import data from '../../shared/networks.json' with { type: 'json' }
import { expect, go, test as base } from './wallet.ts'

export const ETH = 10n ** 18n
export const BASE = 'eip155:8453'
export const usdc = data.networks.find((n) => n.id === 'base')!.tokens.find((t) => t.symbol === 'USDC')!.address as Hex
export const TOKO = { name: 'Toko Kopi', url: 'https://toko.example/bayar' }
export const stranger = () => privateKeyToAddress(generatePrivateKey())
export const ask = <T = unknown>(session: AppSession, method: string, params: unknown, timeoutMs = 25_000) => session.request({ chainId: BASE, method, params }, { timeoutMs }) as Promise<T>
/** What an app gets when its request fails. */
export const refusal = (request: Promise<unknown>) => request.then(() => 'approved', (e: unknown) => (e instanceof RpcError ? e.code : e instanceof JabatError ? e.code : e))

let relay: Relay
/** One relay for each worker. A hook would belong only to the first of the files that share it. */
export const test = base.extend<object, { relay: Relay }>({
  relay: [async ({}, use) => { relay = await startRelay({ port: 0 }); await use(relay); await relay.close() }, { scope: 'worker', auto: true }],
})
export const sheet = (page: Page) => page.getByRole('dialog')

type Options = Partial<Omit<Parameters<typeof createPairing>[0], 'relayUrl'>>
/** An app shows its link, and the user pastes it. */
export async function offer(page: Page, options: Options = {}) {
  const pairing = await createPairing({ metadata: TOKO, chains: [BASE], ...options, relayUrl: relay.url })
  await go(page, '#/apps/connect')
  await page.getByLabel('Tautan sambungan').fill(pairing.uri)
  await page.getByRole('button', { name: 'Lanjut' }).click()
  await expect(page.getByRole('heading', { name: /ingin tersambung/ })).toBeVisible()
  return pairing
}
export async function connect(page: Page, options: Options = {}): Promise<AppSession> {
  const pairing = await offer(page, options)
  await page.getByRole('button', { name: 'Sambungkan' }).click()
  const session = await pairing.approval
  await expect(page).toHaveURL(/#\/apps$/)
  return session
}
