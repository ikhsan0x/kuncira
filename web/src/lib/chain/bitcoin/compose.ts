// The steps of a transfer that are the same on every network of Bitcoin's kind, wherever its data comes from.
import type { Network } from '../networks'
import { HttpError } from '../servers'
import { type Address, type HistoryItem, type Prepared, Refused, TransferError } from '../types'
import { type Branch, type Coin, scriptAt, scriptOf } from './coin'
import type { Tx } from './explorer'
import { readPlan, writePlan } from './plan'
import { dustOf, select } from './select'
import type { Coins } from './wallet'

const LIFETIME = 10 * 60_000

export function checkAmount(amount: bigint | 'all', balance: bigint) {
  if (amount !== 'all' && amount <= 0n) throw new TransferError('amount')
  if (amount !== 'all' && amount > balance) throw new TransferError('balance')
}

type Order = {
  coin: Coin; from: string; to: Address; amount: bigint | 'all'; rate: number; coins: Coins[]
  /** The number of the key that the change goes to. */
  back: number
  /** A whole earlier transaction, whose hash was checked. */
  earlier: (txid: string) => Promise<string>
  flip: () => boolean
}
export async function compose({ coin, from, to, amount, rate, coins, back, earlier, flip }: Order): Promise<Prepared> {
  const script = scriptOf(coin, to)
  const least = dustOf(coin, script)
  if (amount !== 'all' && amount < least) throw new TransferError('min-send', undefined, least)
  const waiting = coins.some((c) => !c.settled)
  const choice = select(coin, coins.filter((c) => c.settled), amount, script, BigInt(rate))
  if (!choice) throw new TransferError(waiting ? 'waiting' : 'gas')
  if (choice.amount < least) throw new TransferError('min-send', undefined, least)

  const chosen = choice.inputs.toSorted((a, b) => (a.txid < b.txid ? -1 : a.txid > b.txid ? 1 : a.vout - b.vout))
  const ids = [...new Set(chosen.map((c) => c.txid))]
  // Free servers limit how much can be asked at once.
  await Promise.all(Array.from({ length: 4 }, async () => { for (let id = ids.pop(); id; id = ids.pop()) await earlier(id) }))
  const inputs = await Promise.all(chosen.map(async (c) => ({ txid: c.txid, vout: c.vout, path: [c.spot.branch, c.spot.index] as [Branch, number], from: await earlier(c.txid) })))
  const outputs = [{ script, value: choice.amount }, ...(choice.change ? [{ script: scriptAt(coin, from, coin.legacy ? 0 : 1, back), value: choice.change }] : [])]
  // The order of the outputs must not tell which one is the change.
  const swap = outputs.length > 1 && flip()
  if (swap) outputs.reverse()
  const unsigned = writePlan({ inputs, outputs, change: choice.change ? [swap ? 0 : 1, back] : null })
  const read = readPlan(coin, from, unsigned)
  if (read.to !== to || read.amount !== choice.amount || read.fee !== choice.fee || (amount !== 'all' && read.amount !== amount)) throw new Error('The transaction does not match the request')
  return { unsigned, transfer: { to, asset: 'native', amount: read.amount }, maxFee: read.fee, stale: Date.now() + LIFETIME, notes: amount === 'all' && waiting ? ['waiting'] : [] }
}

/** Decides from what every server said about a sent transaction. Servers can fall behind, so one that took it settles the matter. */
export function settle(answers: (Error | null)[]) {
  const verdicts = answers.map((a) => {
    // What Bitcoin Core answers when it will not take a transaction.
    const reason = a instanceof HttpError && a.status === 400 ? /-2[2567]\b.*/.exec(a.body)?.[0] : undefined
    return reason ? (/already|known/i.test(reason) ? null : new Refused(reason.slice(0, 160))) : a
  })
  if (verdicts.some((v) => v === null)) return
  throw verdicts.find((v) => !(v instanceof Refused)) ?? verdicts[0]!
}

export function itemsOf(coin: Coin, network: Network, txs: Tx[], owns: (address: Address) => boolean): { items: HistoryItem[]; hidden: number } {
  let hidden = 0
  const items: HistoryItem[] = []
  for (const t of txs) {
    const others = t.outputs.filter((o) => o.address && !owns(o.address))
    const back = t.outputs.filter((o) => owns(o.address))
    const [paid, got] = [t.inputs.some((i) => owns(i.address)), back.reduce((n, o) => n + o.value, 0n)]
    if (!paid && got < coin.smallest) { hidden++; continue }
    const direction = !paid ? 'in' : others.length ? 'out' : 'self'
    const other = direction === 'out' ? others[0]!.address : direction === 'in' ? t.inputs.find((i) => i.address)?.address : undefined
    items.push({
      hash: t.id, networkId: network.id, direction, other: other ?? back[0]?.address ?? '', asset: 'native', symbol: network.native.symbol, decimals: network.native.decimals,
      amount: (direction === 'out' ? others.reduce((n, o) => n + o.value, 0n) : got).toString(), time: t.time || Date.now(), status: t.confirmed ? 'success' : 'pending', ...(paid ? { fee: t.fee.toString() } : {}),
    })
  }
  return { items, hidden }
}
