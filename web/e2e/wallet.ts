import { test as base, expect, type Page } from '@playwright/test'
import data from '../../shared/networks.json' with { type: 'json' }
import { newMnemonic } from '../src/lib/vault/entropy.ts'
import { BitcoinNode } from './bitcoin.ts'
import { portOf } from './chains.ts'
import { DogecoinNode } from './dogecoin.ts'
import { SolanaNode } from './solana.ts'
import { SuiNode } from './sui.ts'
import { TonNode } from './ton.ts'
import { TronNode } from './tron.ts'
import { answer, XrpLedger } from './xrp.ts'

export { expect }
export const PASSWORD = 'kopi hujan sore 77'
const HOSTS = new Map(data.networks.flatMap((n) => [...n.rpc, ...(n.history ?? [])].map((url) => [new URL(url).host, n.id])))
/** The longest path first. */
const BITCOIN = Map.groupBy(data.networks.filter((n) => /^(bitcoin|litecoin)/.test(n.family)).flatMap((n) => n.rpc.map((u) => [new URL(u).host, new URL(u).pathname, n.id] as const)), ([host]) => host)
  .entries().reduce((all, [host, list]) => all.set(host, list.map(([, path, id]) => [path, id] as [string, string]).sort(([a], [b]) => b.length - a.length)), new Map<string, [string, string][]>())
const DOGE = new Set(data.networks.filter((n) => n.family.startsWith('dogecoin')).flatMap((n) => [...n.rpc, ...n.history!].map((u) => new URL(u).host)))
const SOLANA = new Set(data.networks.filter((n) => n.family === 'solana').map((n) => n.id))
const TON = new Set(data.networks.filter((n) => n.family.startsWith('ton')).map((n) => n.id))
const TRON = new Set(data.networks.filter((n) => n.family === 'tron').map((n) => n.id))
export type Traffic = { down: Set<string>; hosts: Set<string>; asked: { id: string; body: string }[]; tron: TronNode; solana: SolanaNode; bitcoin: BitcoinNode; litecoin: BitcoinNode; dogecoin: DogecoinNode; xrp: XrpLedger; sui: SuiNode; ton: TonNode; problems: string[]; hideReceipts?: boolean; gas?: bigint; /** Lets a server lie: it gets the host, the question and the true answer. */ lie?: (host: string, asked: string, answer: string) => string | undefined; etherscan?: (query: URLSearchParams) => unknown }

/** Sends the app's requests to the local chains and records anything it should not do. */
export const test = base.extend<{ traffic: Traffic }>({
  traffic: [async ({ context }, use) => {
    const traffic: Traffic = { down: new Set(), hosts: new Set(), asked: [], tron: new TronNode(), solana: new SolanaNode(), bitcoin: new BitcoinNode(), litecoin: new BitcoinNode('litecoin'), dogecoin: new DogecoinNode(), xrp: new XrpLedger(), sui: new SuiNode(), ton: new TonNode(), problems: [] }
    await context.route((url) => !['127.0.0.1:8420', 'localhost:8420'].includes(url.host) && url.protocol.startsWith('http'), async (route) => {
      const url = new URL(route.request().url())
      traffic.hosts.add(url.host)
      const headers = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' }
      if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers })
      if (url.host === 'api.etherscan.io' && traffic.etherscan) return route.fulfill({ json: traffic.etherscan(url.searchParams), headers })
      // One host can serve a network and its test network.
      const doge = !DOGE.has(url.host) ? undefined : /testnet|DOGETEST/.test(url.href) ? 'dogecoin-testnet' : 'dogecoin'
      const id = doge ?? BITCOIN.get(url.host)?.find(([path]) => url.pathname.startsWith(`${path}/`))?.[1] ?? HOSTS.get(url.host)
      if (!id || traffic.down.has(id)) return route.abort()
      const post = route.request().postData() ?? ''
      traffic.asked.push({ id, body: post })
      if (doge) { const { status, body } = await (doge === 'dogecoin' ? traffic.dogecoin : new DogecoinNode(doge)).at(url, route.request().postData() ?? undefined); return route.fulfill({ status, body, headers }) }
      const base = BITCOIN.get(url.host)?.find(([, n]) => n === id)?.[0]
      if (base) {
        const node = id === 'bitcoin' ? traffic.bitcoin : id === 'litecoin' ? traffic.litecoin : new BitcoinNode(id)
        const { status, body } = await node[base.endsWith('/v2') ? 'answerBook' : 'answer'](url.pathname.slice(base.length), url.searchParams, route.request().postData() ?? undefined)
        return route.fulfill({ status, body, headers })
      }
      if (id.startsWith('sui')) { const { status, body } = await (id === 'sui' ? traffic.sui : new SuiNode(id)).answer(post); return route.fulfill({ status, body, headers }) }
      if (id.startsWith('xrp')) { const { status, body } = await answer(id === 'xrp' ? traffic.xrp : new XrpLedger(1), post); return route.fulfill({ status, body, headers }) }
      if (TON.has(id)) { const { status, body } = await (id === 'ton' ? traffic.ton : new TonNode(id)).answer(url.host, url.pathname.replace('/api/v2', ''), url.searchParams, post || undefined); return route.fulfill({ status, body, headers }) }
      if (SOLANA.has(id)) return route.fulfill({ json: traffic.solana.answer(id, post), headers })
      if (TRON.has(id)) return route.fulfill({ json: await traffic.tron.answer(id, url, post), headers })
      if (traffic.hideReceipts && post.includes('eth_getTransactionReceipt')) return route.fulfill({ json: { jsonrpc: '2.0', id: JSON.parse(post).id, result: null }, headers })
      if (traffic.gas && post.includes('eth_estimateGas')) return route.fulfill({ json: { jsonrpc: '2.0', id: JSON.parse(post).id, result: `0x${traffic.gas.toString(16)}` }, headers })
      const res = await fetch(`http://127.0.0.1:${portOf(id)}`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: post })
      const honest = await res.text()
      return route.fulfill({ status: 200, body: traffic.lie?.(url.host, post, honest) ?? honest, contentType: 'application/json', headers })
    })
    context.on('page', (page) => {
      page.on('pageerror', (e) => traffic.problems.push(`error: ${e.message}`))
      page.on('console', (m) => { if (m.type() === 'error' && !/net::ERR|Failed to load resource/.test(m.text())) traffic.problems.push(m.text()) })
    })
    await context.addInitScript(() => document.addEventListener('securitypolicyviolation', (e) => console.error(`CSP ${e.violatedDirective} ${e.blockedURI} ${e.sample}`)))
    await use(traffic)
    expect(traffic.problems).toEqual([])
  }, { auto: true }],
})

export async function choosePassword(page: Page, password = PASSWORD) {
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByLabel('Ulangi password').fill(password)
}
/** Imports a phrase made just now, and returns it with the address the app shows. */
export async function importWallet(page: Page, phrase = newMnemonic(12)) {
  await page.goto('/')
  await page.getByRole('button', { name: 'Pakai seed phrase yang ada' }).click()
  await page.getByLabel('Seed phrase').fill(phrase)
  await page.getByRole('button', { name: 'Lanjut buat password' }).click()
  await choosePassword(page)
  await page.getByRole('button', { name: 'Pulihkan wallet' }).click()
  await expect(page.getByRole('heading', { name: 'Saldo total' })).toBeVisible()
  return { phrase, address: await readAddress(page) }
}
/** Follows a link, like a user does. Typing an address reloads the page, which locks the wallet. */
export async function go(page: Page, hash: string) {
  await page.evaluate((href) => { const a = document.createElement('a'); a.href = href; document.body.append(a); a.click(); a.remove() }, hash)
  await page.waitForURL((url) => url.hash === hash)
}
export async function readAddress(page: Page, network = 'base') {
  await go(page, `#/receive/${network}`)
  const address = (await page.locator('[data-address]').getAttribute('data-address'))!
  await go(page, '#/')
  return address as `0x${string}`
}
/** Reads new balances by locking and opening the wallet again. */
export async function reopen(page: Page) {
  await go(page, '#/')
  await page.getByRole('button', { name: 'Kunci sekarang' }).filter({ visible: true }).click()
  await unlock(page)
}
export async function unlock(page: Page, password = PASSWORD) {
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Buka wallet' }).click()
  await expect(page.getByRole('heading', { name: 'Wallet terkunci' })).toBeHidden()
}
