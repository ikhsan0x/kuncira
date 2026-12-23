// Reads transactions from the network. Servers give them as the original bytes, whose hash is the ID.
import { bytesToHex } from 'viem'
import { type Cell, Reader } from './cell'

/** `from` is null for a message from outside, such as an order of the owner. */
export type Message = { hash: string; from: string | null; to: string | null; external: boolean; value: bigint; bounced: boolean; body: Cell; fee: bigint }
export type Tx = { hash: string; lt: bigint; time: number; fee: bigint; in: Message | null; out: Message[] }
const hex = (c: Cell) => bytesToHex(c.hash).slice(2)

function readMessage(c: Cell): Message {
  const r = new Reader(c)
  let [from, to, value, bounced, fee]: [string | null, string | null, bigint, boolean, bigint] = [null, null, 0n, false, 0n]
  const outside = r.flag()
  if (!outside) {
    r.bits(2)
    bounced = r.flag()
    ;[from, to, value] = [r.address(), r.address(), r.coins()]
    r.maybe()
    fee = r.coins() + r.coins()
    r.bits(64 + 32)
  } else {
    if (r.flag()) throw new Error('Unsupported message') // events that contracts write down for the outside
    r.address()
    to = r.address()
    r.coins()
  }
  if (r.flag()) {
    if (r.flag()) r.ref()
    else { if (r.flag()) r.bits(5); if (r.flag()) r.bits(2); r.maybe(); r.maybe(); r.maybe() }
  }
  return { hash: hex(c), from, to, external: outside, value, bounced, body: r.flag() ? r.ref() : r.rest(), fee }
}

/** The values of a dictionary, in the order of its keys. */
function values(c: Cell, size: number): Reader[] {
  const r = new Reader(c)
  let length = 0
  if (!r.flag()) { while (r.flag()) length++; r.bits(length) } else {
    const same = r.flag()
    if (same) r.bits(1)
    length = r.num(size ? size.toString(2).length : 0)
    if (!same) r.bits(length)
  }
  if (length > size) throw new Error('The dictionary makes no sense')
  return length === size ? [r] : [...values(r.ref(), size - length - 1), ...values(r.ref(), size - length - 1)]
}

export function readTransaction(c: Cell): Tx {
  const r = new Reader(c)
  if (r.bits(4) !== '0111') throw new Error('Not a transaction')
  r.bytes(32)
  const lt = r.uint(64)
  r.bytes(32); r.uint(64)
  const time = r.num(32) * 1000
  r.bits(15 + 2 + 2)
  const messages = new Reader(r.ref())
  const [first, others] = [messages.maybe(), messages.maybe()]
  const out = others ? values(others, 15).flatMap((v) => { const m = v.ref(); return m.bits.startsWith('11') ? [] : [readMessage(m)] }) : []
  return { hash: hex(c), lt, time, fee: r.coins(), in: first ? readMessage(first) : null, out }
}
/** The number that says what a message is for. Zero is plain text, and null means that there is nothing in it. */
export const opOf = (m: Message) => { const r = m.body.exotic ? null : new Reader(m.body); return r && r.left >= 32 ? r.num(32) : null }
