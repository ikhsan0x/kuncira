// Everything known about one account, collected from the transactions of its addresses.
import type { Servers } from '../servers'
import type { Address } from '../types'
import { addressAt, type Branch, type Coin } from './coin'
import { explorerOf, type Tx } from './explorer'

/** Wallets look at this many unused addresses after the last used one, so that others find the same coins. */
const GAP = 20
/** A server that claims every address was used would otherwise keep the wallet busy forever. */
const MOST_ADDRESSES = 1000

export type Spot = { branch: Branch; index: number }
export type Coins = { txid: string; vout: number; value: bigint; spot: Spot; settled: boolean }

export class Wallet {
  readonly spots = new Map<Address, Spot>()
  readonly txs = new Map<string, Tx>()
  /** How many addresses of each branch were asked about so far, and the first one that was never used. */
  readonly asked: [number, number] = [0, 0]
  readonly next: [number, number] = [0, 0]
  time = 0
  /** The newest block, as far as it had to be asked for. */
  height = 0
  busy: Promise<void> | undefined

  /** Coins that no known transaction has spent. Coins from others are settled once they are in a block, or in enough of them. */
  coins(): Coins[] {
    const settled = (t: Tx) => (t.confirmed ? t.delay === 1 || this.height - t.height + 1 >= t.delay : t.inputs.every((i) => this.spots.has(i.address)))
    const spent = new Set([...this.txs.values()].flatMap((t) => t.inputs.map((i) => `${i.txid}:${i.vout}`)))
    return [...this.txs.values()].flatMap((t) => t.outputs.flatMap((o, vout) => {
      const spot = this.spots.get(o.address)
      if (!spot || spent.has(`${t.id}:${vout}`)) return []
      return [{ txid: t.id, vout, value: o.value, spot, settled: settled(t) }]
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

/** Brings the account up to date. Questions that come at the same time share one answer. */
export function sync(servers: Servers, coin: Coin, owner: string, wallet: Wallet, maxAge = 0): Promise<void> {
  if (wallet.busy) return wallet.busy
  if (Date.now() - wallet.time < maxAge) return Promise.resolve()
  wallet.busy = servers.talk(async (server) => {
    const explorer = explorerOf(server)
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
      const found = await explorer.collect(explorer.single() ? old.filter((a) => watch(wallet, wallet.spots.get(a)!, a)) : old, known)
      keep(found)
      // One that waited for a block and is not in the list any more was replaced, or it is on a later page.
      const seen = new Set(found.map((t) => t.id))
      for (const [id, t] of wallet.txs) if (!t.confirmed && !seen.has(id)) { const now = await explorer.one(id); if (now) wallet.txs.set(id, now); else wallet.txs.delete(id) }
    }
    for (;;) {
      if (Math.max(...wallet.next) > MOST_ADDRESSES) throw new Error('This account has too many addresses for a free server')
      const goal = [wallet.next[0] + GAP, wallet.next[1] + GAP]
      const fresh = list(wallet.asked, goal)
      if (!fresh.length) break
      keep(await explorer.collect(fresh, () => false))
      wallet.asked[0] = Math.max(wallet.asked[0], goal[0]!)
      wallet.asked[1] = Math.max(wallet.asked[1], goal[1]!)
    }
    if (wallet.coins().some((c) => !c.settled && wallet.txs.get(c.txid)!.confirmed)) wallet.height = await explorer.height()
    wallet.time = Date.now()
  }).finally(() => { wallet.busy = undefined })
  return wallet.busy
}
/** With one question for each address, only those that are likely to change are asked about again. */
function watch(wallet: Wallet, spot: Spot, address: Address) {
  const near = spot.index >= wallet.next[spot.branch] - 2 && spot.index < wallet.next[spot.branch] + 3
  return near || wallet.coins().some((c) => c.spot.branch === spot.branch && c.spot.index === spot.index) || [...wallet.txs.values()].some((t) => !t.confirmed && [...t.inputs, ...t.outputs].some((p) => p.address === address))
}
