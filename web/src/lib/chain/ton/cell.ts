// The cells in which TON keeps everything: up to 1023 bits, and up to four references to other cells.
import { bytesToHex, concat, hexToBytes, sha256 } from 'viem'

const toBits = (bytes: Uint8Array) => Array.from(bytes, (b) => b.toString(2).padStart(8, '0')).join('')
const toBytes = (bits: string) => Uint8Array.from(bits.match(/.{8}/g) ?? [], (b) => parseInt(b, 2))
/** A part of a byte at the end is marked by one bit, and filled up with zeros. */
const padded = (bits: string) => (bits.length % 8 ? `${bits}1`.padEnd(Math.ceil(bits.length / 8) * 8, '0') : bits)
/** Refers to code that the network keeps in its library. */
const LIBRARY = 2

export class Cell {
  readonly bits: string
  readonly refs: readonly Cell[]
  readonly exotic: boolean
  readonly depth: number
  /** Names the cell and everything below it. */
  readonly hash: Uint8Array

  /** `known` stands for a cell of which only the hash and the depth matter. */
  constructor(bits: string, refs: readonly Cell[] = [], exotic = false, known?: { hash: Uint8Array; depth: number }) {
    if (bits.length > 1023 || refs.length > 4) throw new Error('Too much for one cell')
    if (exotic && (bits.length !== 264 || refs.length || parseInt(bits.slice(0, 8), 2) !== LIBRARY)) throw new Error('Unsupported cell')
    this.bits = bits
    this.refs = refs
    this.exotic = exotic
    this.depth = known ? known.depth : refs.length ? Math.max(...refs.map((r) => r.depth)) + 1 : 0
    if (this.depth > 512) throw new Error('Too many cells')
    this.hash = known ? known.hash : sha256(concat([this.head(), ...refs.map((r) => Uint8Array.of(r.depth >> 8, r.depth & 255)), ...refs.map((r) => r.hash)]), 'bytes')
  }
  /** Two bytes that describe the cell, and its own bits. */
  head() { return concat([Uint8Array.of(this.refs.length + (this.exotic ? 8 : 0), Math.floor(this.bits.length / 8) + Math.ceil(this.bits.length / 8)), toBytes(padded(this.bits))]) }
}

export class Builder {
  #bits = ''
  readonly #refs: Cell[] = []
  bits(text: string) { this.#bits += text; return this }
  uint(value: bigint | number, size: number) {
    const bits = BigInt(value).toString(2)
    if (BigInt(value) < 0n || bits.length > size) throw new Error('The number does not fit')
    return this.bits(bits.padStart(size, '0'))
  }
  bytes(value: Uint8Array) { return this.bits(toBits(value)) }
  /** An amount: its size in bytes, and then the number. */
  coins(value: bigint) { const size = value ? Math.ceil(value.toString(2).length / 8) : 0; return this.uint(size, 4).bits(size ? value.toString(2).padStart(size * 8, '0') : '') }
  /** An account is written as `workchain:hash`. Null stands for no address. */
  address(account: string | null) {
    if (account === null) return this.bits('00')
    const [chain, hash] = account.split(':') as [string, string]
    return this.bits('100').uint(Number(chain) & 255, 8).bytes(hexToBytes(`0x${hash}`))
  }
  ref(cell: Cell) { this.#refs.push(cell); return this }
  maybe(cell: Cell | null) { return cell ? this.bits('1').ref(cell) : this.bits('0') }
  cell(content: Cell) { for (const r of content.refs) this.ref(r); return this.bits(content.bits) }
  end = () => new Cell(this.#bits, this.#refs)
}
export const cell = () => new Builder()

export class Reader {
  readonly #cell: Cell
  #at = 0
  #ref = 0
  constructor(cell: Cell) { if (cell.exotic) throw new Error('Unsupported cell'); this.#cell = cell }
  bits(size: number) {
    if (this.#at + size > this.#cell.bits.length) throw new Error('The cell ends too early')
    return this.#cell.bits.slice(this.#at, (this.#at += size))
  }
  uint(size: number): bigint { return size ? BigInt(`0b${this.bits(size)}`) : 0n }
  num = (size: number) => Number(this.uint(size))
  flag = () => this.bits(1) === '1'
  bytes = (size: number) => toBytes(this.bits(size * 8))
  coins() { return this.uint(this.num(4) * 8) }
  address(): string | null {
    const kind = this.bits(2)
    if (kind === '00') return null
    if (kind !== '10' || this.flag()) throw new Error('Unsupported address')
    return `${Number(BigInt.asIntN(8, this.uint(8)))}:${bytesToHex(this.bytes(32)).slice(2)}`
  }
  ref(): Cell { const r = this.#cell.refs[this.#ref++]; if (!r) throw new Error('The cell ends too early'); return r }
  maybe = () => (this.flag() ? this.ref() : null)
  get left() { return this.#cell.bits.length - this.#at }
  /** What was not read yet. */
  rest = () => new Cell(this.#cell.bits.slice(this.#at), this.#cell.refs.slice(this.#ref))
  done() { if (this.left || this.#ref < this.#cell.refs.length) throw new Error('The cell holds more than expected') }
}

function crc32c(data: Uint8Array): Uint8Array {
  let crc = 0xffff_ffff
  for (const b of data) { crc ^= b; for (let i = 0; i < 8; i++) crc = crc & 1 ? (crc >>> 1) ^ 0x82f6_3b78 : crc >>> 1 }
  const n = ~crc >>> 0
  return Uint8Array.of(n & 255, (n >>> 8) & 255, (n >>> 16) & 255, n >>> 24)
}
const MAGIC = 0xb5ee_9c72
const name = (c: Cell) => bytesToHex(c.hash)

/** Writes a cell with everything below it as a "bag of cells", in the order that TON's own library uses. */
export function toBag(root: Cell): Uint8Array {
  const order: Cell[] = []
  const seen = new Set<string>()
  const visit = (c: Cell) => { if (seen.has(name(c))) return; seen.add(name(c)); for (const r of c.refs.toReversed()) visit(r); order.unshift(c) }
  visit(root)
  const place = new Map(order.map((c, i) => [name(c), i]))
  const number = (n: number, size: number) => hexToBytes(`0x${n.toString(16).padStart(size * 2, '0')}`)
  const size = order.length < 256 ? 1 : 2
  const cells = concat(order.map((c) => concat([c.head(), ...c.refs.map((r) => number(place.get(name(r))!, size))])))
  const width = Math.max(1, Math.ceil(cells.length.toString(2).length / 8))
  // No index, but a checksum.
  const bag = concat([number(MAGIC, 4), Uint8Array.of(0x40 | size, width), number(order.length, size), number(1, size), number(0, size), number(cells.length, width), number(0, size), cells])
  return concat([bag, crc32c(bag)])
}

/** Reads a bag with a single root. */
export function fromBag(bag: Uint8Array): Cell {
  let at = 0
  const take = (n: number) => { if (at + n > bag.length) throw new Error('The data ends too early'); return bag.subarray(at, (at += n)) }
  const number = (n: number) => take(n).reduce((sum, b) => sum * 256 + b, 0)
  if (number(4) !== MAGIC) throw new Error('Not a bag of cells')
  const flags = number(1)
  const [size, width] = [flags & 7, number(1)]
  if (flags & 0x38 || size < 1 || size > 4 || width < 1 || width > 8) throw new Error('Unsupported bag of cells')
  const [count, roots, absent, total] = [number(size), number(size), number(size), number(width)]
  if (roots !== 1 || absent || count < 1 || count > 10_000) throw new Error('Unsupported bag of cells')
  const root = number(size)
  if (flags & 0x80) take(count * width)
  const end = at + total
  const parts = Array.from({ length: count }, (_, i) => {
    const [d1, d2] = [number(1), number(1)]
    if (d1 & 0xf0 || (d1 & 7) > 4) throw new Error('Unsupported cell')
    let bits = toBits(take(Math.ceil(d2 / 2)))
    if (d2 % 2) bits = bits.slice(0, bits.lastIndexOf('1'))
    const refs = Array.from({ length: d1 & 7 }, () => number(size))
    if (refs.some((r) => r <= i || r >= count)) throw new Error('The cells are out of order')
    return { bits, refs, exotic: !!(d1 & 8) }
  })
  if (at !== end) throw new Error('The data has another length')
  if (flags & 0x40) { const sum = crc32c(bag.subarray(0, at)); if (take(4).some((b, i) => b !== sum[i])) throw new Error('The checksum is wrong') }
  if (at !== bag.length) throw new Error('The data has another length')
  const cells: Cell[] = []
  for (let i = count - 1; i >= 0; i--) cells[i] = new Cell(parts[i]!.bits, parts[i]!.refs.map((r) => cells[r]!), parts[i]!.exotic)
  return cells[root]!
}
export const hexBag = (hex: string) => { if (!/^([0-9a-f]{2})+$/.test(hex)) throw new Error('Expected hexadecimal digits'); return fromBag(hexToBytes(`0x${hex}`)) }
