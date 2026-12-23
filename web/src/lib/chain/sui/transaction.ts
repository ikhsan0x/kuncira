// The bytes of a transfer on Sui, in its own format (BCS). Only three small programs are ever written, and every other one is refused.
import { ed25519 } from '@noble/curves/ed25519.js'
import { base58, base64 } from '@scure/base'
import { same } from '../bytes'
import type { Address } from '../types'
import { addressOfKey, checkCoinType, digestBytes, fromBytes, hash, SUI, toBytes } from './address'

/** One version of a coin object. */
export type Ref = { id: Address; version: bigint; digest: string }
export type Order = {
  sender: Address; to: Address
  /** The full name of the coin, and how much of it to send. */
  coin: string; amount: bigint
  /** The coin objects to take it from, and how much comes from the balance that the address itself holds. */
  coins: Ref[]; held: bigint
  /** The SUI objects that pay the fee. When there are none, the balance of the address pays it. */
  gas: Ref[]; price: bigint; budget: bigint
  /** The transfer works from the first to the last of these epochs, which take a day each. */
  first: number; last: number
  /** Makes two equal transfers different. Only used without gas objects. */
  nonce: number
}

class Writer {
  bytes: number[] = []
  raw(part: Iterable<number>) { this.bytes.push(...part); return this }
  int(n: bigint | number, size: number) { let v = BigInt(n); if (v < 0n || v >= 1n << BigInt(size * 8)) throw new Error('Out of range'); for (let i = 0; i < size; i++) { this.bytes.push(Number(v & 255n)); v >>= 8n } return this }
  /** A length, seven bits at a time. */
  count(n: number) { while (n > 127) { this.bytes.push((n & 127) | 128); n >>= 7 } this.bytes.push(n); return this }
  text(s: string) { const b = new TextEncoder().encode(s); return this.count(b.length).raw(b) }
  list<T>(items: T[], write: (item: T) => unknown) { this.count(items.length); items.forEach(write); return this }
  ref(r: Ref) { return this.raw(toBytes(r.id)).int(r.version, 8).count(32).raw(digestBytes(r.digest)) }
  /** The type of a coin: a structure without parameters. */
  type(coin: string) { const [id, module, name] = coin.split('::') as [string, string, string]; return this.raw([7]).raw(toBytes(id)).text(module).text(name).count(0) }
  call(module: string, name: string, coin: string, args: number[][]) { return this.raw([0]).raw(FRAMEWORK).text(module).text(name).count(1).type(coin).list(args, (a) => this.raw(a)) }
}
const FRAMEWORK = toBytes(`0x${'2'.padStart(64, '0')}`)
/** What a command works with: the coin that pays the fee, an input, or the result of an earlier command. */
const GAS = [0]
const input = (n: number) => [1, n & 255, n >> 8]
const result = (n: number) => [3, n & 255, n >> 8, 0, 0]

export function encodeOrder(o: Order, chain: string): Uint8Array {
  const { coins, held, amount, coin } = o
  // SUI is cut from the coins that pay the fee anyway.
  const simple = coin === SUI && !coins.length && !held && o.gas.length > 0
  if (amount <= 0n || (!simple && !coins.length && held !== amount) || (held > amount) || (!coins.length && !held && !simple)) throw new Error('Unsupported transaction')
  const w = new Writer().raw([0, 0])
  const whole = !simple && !coins.length
  w.count(coins.length + (held ? 1 : 0) + (whole ? 0 : 1) + 1)
  for (const c of coins) w.raw([1, 0]).ref(c)
  if (held) w.raw([2, 0]).int(held, 8).raw([0]).type(coin).raw([0])
  if (!whole) w.raw([0]).count(8).int(amount, 8)
  w.raw([0]).count(32).raw(toBytes(o.to))
  const at = { held: coins.length, amount: coins.length + (held ? 1 : 0), to: coins.length + (held ? 1 : 0) + (whole ? 0 : 1) }

  const parts = [...coins.slice(1).map((_, i) => input(i + 1)), ...(held ? [result(0)] : [])]
  const commands: (() => void)[] = []
  if (held) commands.push(() => w.call('coin', 'redeem_funds', coin, [input(at.held)]))
  if (coins.length) {
    if (parts.length) commands.push(() => w.raw([3]).raw(input(0)).list(parts, (p) => w.raw(p)))
    // This call names the coin. If a server gave another kind of coin, the network refuses the whole transfer.
    commands.push(() => w.call('coin', 'split', coin, [input(0), input(at.amount)]))
  }
  if (simple) commands.push(() => w.raw([2]).raw(GAS).list([input(at.amount)], (a) => w.raw(a)))
  const last = commands.length - 1
  commands.push(() => w.raw([1]).list([result(last)], (a) => w.raw(a)).raw(input(at.to)))
  w.list(commands, (write) => write())

  w.raw(toBytes(o.sender)).list(o.gas, (g) => w.ref(g)).raw(toBytes(o.sender)).int(o.price, 8).int(o.budget, 8)
  if (o.gas.length) return Uint8Array.from(w.raw([1]).int(o.last, 8).bytes)
  return Uint8Array.from(w.raw([2, 1]).int(o.first, 8).raw([1]).int(o.last, 8).raw([0, 0]).count(32).raw(digestBytes(chain)).int(o.nonce, 4).bytes)
}

class Reader {
  #at = 0
  readonly #bytes: Uint8Array
  constructor(bytes: Uint8Array) { this.#bytes = bytes }
  take(n: number) { const part = this.#bytes.slice(this.#at, this.#at + n); if (part.length !== n) throw new Error('Unsupported transaction'); this.#at += n; return part }
  byte = () => this.take(1)[0]!
  int(size: number) { return this.take(size).reduceRight((n, b) => (n << 8n) | BigInt(b), 0n) }
  count() { let n = 0; for (let shift = 0; shift < 21; shift += 7) { const b = this.byte(); n |= (b & 127) << shift; if (b < 128) return n } throw new Error('Unsupported transaction') }
  text = () => new TextDecoder().decode(this.take(this.count()))
  list<T>(read: () => T): T[] { return Array.from({ length: this.count() }, read) }
  is(...bytes: number[]) { for (const b of bytes) if (this.byte() !== b) throw new Error('Unsupported transaction') }
  ref(): Ref { const id = fromBytes(this.take(32)); const version = this.int(8); this.is(32); return { id, version, digest: base58.encode(this.take(32)) } }
  type() { this.is(7); const id = fromBytes(this.take(32)); const coin = checkCoinType(`${id}::${this.text()}::${this.text()}`); this.is(0); if (!coin.address) throw new Error('Unsupported transaction'); return coin.address }
  argument() { const kind = this.byte(); this.take(kind === 0 ? 0 : kind === 3 ? 4 : 2) }
  get done() { return this.#at === this.#bytes.length }
}

/** Reads a transfer back, and refuses everything that this wallet would not write itself. */
export function decodeOrder(bytes: Uint8Array, chain: string): Order {
  const r = new Reader(bytes)
  r.is(0, 0)
  const coins: Ref[] = []
  const pure: Uint8Array[] = []
  let [held, coin] = [0n, SUI]
  r.list(() => {
    const kind = r.byte()
    if (kind === 0) pure.push(r.take(r.count()))
    else if (kind === 1) { r.is(0); coins.push(r.ref()) } else if (kind === 2) { r.is(0); held = r.int(8); r.is(0); coin = r.type(); r.is(0) } else throw new Error('Unsupported transaction')
  })
  // Only the coin is taken from the commands. All of them are compared at the end.
  r.list(() => {
    const kind = r.byte()
    if (kind === 0) { r.take(32); r.text(); r.text(); r.is(1); coin = r.type(); r.list(() => r.argument()) } else if (kind === 1) { r.list(() => r.argument()); r.argument() } else if (kind === 2 || kind === 3) { r.argument(); r.list(() => r.argument()) } else throw new Error('Unsupported transaction')
  })
  const sender = fromBytes(r.take(32))
  const gas = r.list(() => r.ref())
  r.take(32)
  const [price, budget] = [r.int(8), r.int(8)]
  let [first, last, nonce] = [0, 0, 0]
  if (r.byte() === 1) last = Number(r.int(8))
  else { r.is(1); first = Number(r.int(8)); r.is(1); last = Number(r.int(8)); r.is(0, 0); r.take(33); nonce = Number(r.int(4)) }
  const to = pure.at(-1)
  if (!r.done || !to || pure.length > 2) throw new Error('Unsupported transaction')
  const amount = pure.length === 2 ? new Reader(pure[0]!).int(8) : held
  const order: Order = { sender, to: fromBytes(to), coin, amount, coins, held, gas, price, budget, first, last, nonce }
  if (!same(encodeOrder(order, chain), bytes)) throw new Error('Unsupported transaction')
  return order
}

/** What a signature covers: three bytes that name its purpose, and the transaction. */
const digestToSign = (bytes: Uint8Array) => hash(Uint8Array.of(0, 0, 0), bytes)
/** The ID of a transaction, which does not depend on its signature. */
export const idOf = (bytes: Uint8Array) => base58.encode(hash(new TextEncoder().encode('TransactionData::'), bytes))

/** The transaction and its signature, as the servers want both, with a dot between them. */
export function signOrder(unsigned: string, chain: string, key: Uint8Array): string {
  const bytes = base64.decode(unsigned)
  const publicKey = ed25519.getPublicKey(key)
  if (decodeOrder(bytes, chain).sender !== addressOfKey(publicKey)) throw new Error('Another account')
  return `${unsigned}.${base64.encode(Uint8Array.of(0, ...ed25519.sign(digestToSign(bytes), key), ...publicKey))}`
}
/** Confirms that the vault signed exactly these bytes with the account's key. Returns the transaction's ID. */
export function verifySigned(unsigned: string, chain: string, signed: string): string {
  const [text, proof, ...rest] = signed.split('.')
  if (text !== unsigned || !proof || rest.length) throw new Error('The signed transaction differs')
  const [bytes, parts] = [base64.decode(unsigned), base64.decode(proof)]
  const publicKey = parts.slice(65)
  if (parts.length !== 97 || parts[0] !== 0 || addressOfKey(publicKey) !== decodeOrder(bytes, chain).sender || !ed25519.verify(parts.slice(1, 65), digestToSign(bytes), publicKey)) throw new Error('Signed by the wrong account')
  return idOf(bytes)
}
