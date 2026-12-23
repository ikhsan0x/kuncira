// Everything known about one account, collected from the transactions of its addresses.
import { type Json, HttpError, type Server, type Servers, whole } from '../servers'
import type { Address } from '../types'
import { addressAt, type Branch, type Coin } from './coin'

/** Wallets look at this many unused addresses after the last used one, so that others find the same coins. */
const GAP = 20
/** Servers give transactions in pages. An account beyond this is too large for free servers. */
const MOST_PAGES = 40
/** A server that claims every address was used would otherwise keep the wallet busy forever. */
const MOST_ADDRESSES = 1000

export type Spot = { branch: Branch; index: number }
type Party = { address: Address; value: bigint }
export type Tx = { id: string; inputs: (Party & { txid: string; vout: number })[]; outputs: Party[]; fee: bigint; confirmed: boolean; height: number; time: number }
export type Coins = { txid: string; vout: number; value: bigint; spot: Spot; settled: boolean }

export class Wallet {
  readonly spots = new Map<Address, Spot>()
  readonly txs = new Map<string, Tx>()
  /** How many addresses of each branch were asked about so far, and the first one that was never used. */
  readonly asked: [number, number] = [0, 0]
  readonly next: [number, number] = [0, 0]
  time = 0
  busy: Promise<void> | undefined

  /** Coins that no known transaction has spent. Coins from others are settled once they are in a block. */
  coins(): Coins[] {
    const spent = new Set([...this.txs.values()].flatMap((t) => t.inputs.map((i) => `${i.txid}:${i.vout}`)))
    return [...this.txs.values()].flatMap((t) => t.outputs.flatMap((o, vout) => {
      const spot = this.spots.get(o.address)
      if (!spot || spent.has(`${t.id}:${vout}`)) return []
      return [{ txid: t.id, vout, value: o.value, spot, settled: t.confirmed || t.inputs.every((i) => this.spots.has(i.address)) }]
    }))
  }
  /** Newest first. In one block, a transaction that spends another one comes after it. */
  newest(): Tx[] {
    const steps = new Map<string, number>()
    const step = (t: Tx): number => {
      const known = steps.get(t.id)
      if (known !== undefined) return known
      steps.set(t.id, 0)
      const parents = t.inputs.flatMap((i) => { const p = this.txs.get(i.txid); return p && p.height === t.height ? [step(p)] : [] })
      const made = parents.length ? Math.max(...parents) + 1 : 0
      steps.set(t.id, made)
      return made
    }
    return [...this.txs.values()].sort((a, b) => (b.confirmed ? b.height : Infinity) - (a.confirmed ? a.height : Infinity) || step(b) - step(a))
  }
}

const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const array = (value: unknown): unknown[] => { if (!Array.isArray(value)) throw new Error('Expected a list'); return value }
function readTx(value: unknown): Tx {
  const t = object(value)
  const status = object(t.status)
  const party = (value: unknown): Party => { const o = object(value); return { address: String(o.scriptpubkey_address ?? ''), value: whole(o.value) } }
  if (!/^[0-9a-f]{64}$/.test(String(t.txid)) || typeof status.confirmed !== 'boolean') throw new Error('The transaction makes no sense')
  return {
    id: String(t.txid), inputs: array(t.vin).map(object).map((i) => ({ ...party(i.prevout), txid: String(i.txid), vout: Number(i.vout) })), outputs: array(t.vout).map(party),
    fee: whole(t.fee), confirmed: status.confirmed, height: Number(status.block_height ?? 0), time: Number(status.block_time ?? 0) * 1000,
  }
}
const page = async (server: Server, path: string, body?: string) => array(JSON.parse(await server.text(path, body))).map(readTx)

/** One transaction, or null when the server does not know it. */
export async function one(server: Server, id: string): Promise<Tx | null> {
  try { const t = readTx(JSON.parse(await server.text(`/tx/${id}`))); return t.id === id ? t : null } catch (e) { if (e instanceof HttpError && e.status === 404) return null; throw e }
}

/** Servers that cannot answer for many addresses at once. */
const single = new Set<string>()

/** The transactions of these addresses, newest first. It stops at the first page that ends with something already `known`. */
async function collect(server: Server, addresses: Address[], known: (t: Tx) => boolean): Promise<Tx[]> {
  if (!addresses.length) return []
  if (!single.has(server.url)) try {
    const found: Tx[] = []
    for (let pages = 0; pages < MOST_PAGES; pages++) {
      const last = found.at(-1)?.id
      const more = await page(server, `/addresses/txs${last ? `?after_txid=${last}` : ''}`, JSON.stringify(addresses))
      if (more.some((t) => found.some((f) => f.id === t.id))) throw new Error('The server repeats a page')
      found.push(...more)
      if (!more.length || more.some(known)) return found
    }
    throw new Error('This account has too many transactions for a free server')
  } catch (e) { if (!(e instanceof HttpError && [404, 405].includes(e.status))) throw e; single.add(server.url) }

  const found = new Map<string, Tx>()
  const waiting = [...addresses]
  await Promise.all(Array.from({ length: 4 }, async () => {
    for (let address = waiting.shift(); address; address = waiting.shift()) {
      let list = await page(server, `/address/${address}/txs`)
      for (let pages = 0; ; pages++) {
        for (const t of list) found.set(t.id, t)
        const settled = list.filter((t) => t.confirmed)
        if (settled.length < 25 || list.some(known)) break
        if (pages > MOST_PAGES) throw new Error('This account has too many transactions for a free server')
        list = await page(server, `/address/${address}/txs/chain/${settled.at(-1)!.id}`)
      }
    }
  }))
  return [...found.values()]
}

/** Brings the account up to date. Questions that come at the same time share one answer. */
export function sync(servers: Servers, coin: Coin, owner: string, wallet: Wallet, maxAge = 0): Promise<void> {
  if (wallet.busy) return wallet.busy
  if (Date.now() - wallet.time < maxAge) return Promise.resolve()
  wallet.busy = servers.talk(async (server) => {
    const known = (t: Tx) => wallet.txs.get(t.id)?.confirmed === true
    const list = (from: number[], to: number[]) => ([0, 1] as const).flatMap((branch) => Array.from({ length: Math.max(0, to[branch]! - from[branch]!) }, (_, i) => {
      const index = from[branch]! + i
      const address = addressAt(coin, owner, branch, index)
      wallet.spots.set(address, { branch, index })
      return address
    }))
    const keep = (found: Tx[]) => {
      for (const t of found) {
        wallet.txs.set(t.id, t)
        for (const { address } of [...t.outputs, ...t.inputs]) { const s = wallet.spots.get(address); if (s && s.index >= wallet.next[s.branch]) wallet.next[s.branch] = s.index + 1 }
      }
    }
    const old = list([0, 0], wallet.asked)
    if (old.length) {
      const found = await collect(server, single.has(server.url) ? old.filter((a) => watch(wallet, wallet.spots.get(a)!, a)) : old, known)
      keep(found)
      // One that waited for a block and is not in the list any more was replaced, or it is on a later page.
      const seen = new Set(found.map((t) => t.id))
      for (const [id, t] of wallet.txs) if (!t.confirmed && !seen.has(id)) { const now = await one(server, id); if (now) wallet.txs.set(id, now); else wallet.txs.delete(id) }
    }
    for (;;) {
      if (Math.max(...wallet.next) > MOST_ADDRESSES) throw new Error('This account has too many addresses for a free server')
      const goal = [wallet.next[0] + GAP, wallet.next[1] + GAP]
      const fresh = list(wallet.asked, goal)
      if (!fresh.length) break
      keep(await collect(server, fresh, () => false))
      wallet.asked[0] = Math.max(wallet.asked[0], goal[0]!)
      wallet.asked[1] = Math.max(wallet.asked[1], goal[1]!)
    }
    wallet.time = Date.now()
  }).finally(() => { wallet.busy = undefined })
  return wallet.busy
}
/** With one question for each address, only those that are likely to change are asked about again. */
function watch(wallet: Wallet, spot: Spot, address: Address) {
  const near = spot.index >= wallet.next[spot.branch] - 2 && spot.index < wallet.next[spot.branch] + 3
  return near || wallet.coins().some((c) => c.spot.branch === spot.branch && c.spot.index === spot.index) || [...wallet.txs.values()].some((t) => !t.confirmed && [...t.inputs, ...t.outputs].some((p) => p.address === address))
}
