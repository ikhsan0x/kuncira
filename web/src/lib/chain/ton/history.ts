// Finds plain transfers in the transactions of a wallet and of its token accounts.
import type { Network, Token } from '../networks'
import type { HistoryItem, HistoryPage } from '../types'
import { formatAddress, type TonNet } from './address'
import { type Cell, Reader } from './cell'
import { OP, orderId } from './message'
import { type Message, opOf, type Tx } from './transaction'

/** Advertising often comes with a tiny amount. Its text is never shown, and neither is the text of any other incoming transfer. */
const DUST = 10_000_000n
/** The ID that the wallet gave to an order, or null when the transaction was not started by the owner. */
export const orderOf = (t: Tx) => (t.in?.external && t.in.to ? orderId(t.in.to, t.in.body) : null)

/** A token order: the amount, and who it is for. */
export function readTokenOrder(body: Cell) {
  const r = new Reader(body)
  r.uint(32 + 64)
  return { amount: r.coins(), to: r.address() }
}
/** The number that ties the messages of one token transfer together. */
export const queryOf = (body: Cell) => { const r = new Reader(body); r.uint(32); return r.uint(64) }
function readArrival(m: Message) {
  const r = new Reader(m.body)
  r.uint(32 + 64)
  return { amount: r.coins(), from: r.address() }
}
/** Whether a token account passed an order on. Null when it did not see it yet. */
export function passedOn(order: Message, seen: Tx[]): boolean | null {
  const t = seen.find((t) => t.in?.hash === order.hash)
  return t ? t.out.some((m) => opOf(m) === OP.arrive) : null
}

/** `boxes` are the owner's token accounts, each with its token and its transactions. */
export function readRows(net: TonNet, network: Network, own: Tx[], boxes: Map<string, { token: Token; txs: Tx[] }>): HistoryPage {
  const items: HistoryItem[] = []
  let hidden = 0
  const add = (t: Tx, hash: string, direction: HistoryItem['direction'], other: string, amount: bigint, token: Token | null, more: Partial<HistoryItem> = {}) => {
    const coin = token ?? network.native
    items.push({ hash, networkId: network.id, direction, other: formatAddress(net, other), asset: token?.address ?? 'native', symbol: coin.symbol, decimals: coin.decimals, amount: amount.toString(), time: t.time, status: 'success', ...more })
  }
  const quiet = (work: () => void) => { try { work() } catch { /* a message in a form that no wallet uses */ } }
  for (const t of own) quiet(() => {
    const order = orderOf(t)
    if (order) for (const m of t.out) quiet(() => {
      if (!m.to) return
      const box = boxes.get(m.to)
      const fee = { fee: (t.fee + m.fee).toString() }
      if (box && opOf(m) === OP.transfer) {
        const { amount, to } = readTokenOrder(m.body)
        if (to) add(t, order, to === t.in!.to ? 'self' : 'out', to, amount, box.token, passedOn(m, box.txs) === false ? { status: 'failed' } : {})
      } else add(t, order, m.to === t.in!.to ? 'self' : 'out', m.to, m.value, null, fee)
    })
    else if (t.in?.from && t.in.value > 0n) {
      // What is left of the TON that went along with a token, and the notice that a token arrived.
      if ([OP.rest, OP.notice].includes(opOf(t.in) as never) || boxes.has(t.in.from) || t.in.from === t.in.to) return
      if (t.in.value >= DUST) add(t, t.hash, 'in', t.in.from, t.in.value, null)
      else hidden++
    }
  })
  for (const { token, txs } of boxes.values()) for (const t of txs) quiet(() => {
    if (!t.in || t.in.bounced || opOf(t.in) !== OP.arrive) return
    const { amount, from } = readArrival(t.in)
    if (!from || amount === 0n) return
    if (amount >= (token.custom ? 1n : 10n ** BigInt(Math.max(0, token.decimals - 2)))) add(t, t.hash, 'in', from, amount, token)
    else hidden++
  })
  return { items: items.sort((a, b) => b.time - a.time), hidden }
}
