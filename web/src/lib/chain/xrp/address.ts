// Addresses of the XRP Ledger: the classic ones that begin with r, and the longer ones that hold a destination tag as well.
import { sha256 } from '@noble/hashes/sha2.js'
import { base58xrp } from '@scure/base'
import { same } from '../bytes'
import type { Address, AddressCheck } from '../types'

/** `long` is how an address with a tag begins, as bytes and as text. */
export type XrpNet = { testnet: boolean; long: [number, number]; start: string }
export const MAINNET: XrpNet = { testnet: false, long: [0x05, 0x44], start: 'r, X' }
export const TESTNET: XrpNet = { testnet: true, long: [0x04, 0x93], start: 'r, T' }

const sum = (bytes: Uint8Array) => sha256(sha256(bytes)).slice(0, 4)
export const formatAccount = (id: Uint8Array): Address => { const body = Uint8Array.of(0, ...id); return base58xrp.encode(Uint8Array.of(...body, ...sum(body))) }
/** Bytes whose last four prove the others, or null. */
function open(text: string, size: number): Uint8Array | null {
  let bytes: Uint8Array
  try { bytes = base58xrp.decode(text) } catch { return null }
  return bytes.length === size + 4 && same(bytes.slice(-4), sum(bytes.slice(0, -4))) ? bytes.slice(0, -4) : null
}
export function parseAccount(text: string): Uint8Array {
  const bytes = open(text, 21)
  if (!bytes || bytes[0] !== 0) throw new Error('Not an address')
  return bytes.slice(1)
}

const ALPHABET = /^[rpshnaf39wBUDNEGHJKLM4PQRST7VWXYZ2bcdeCg65jkm8oFqi1tuvAxyz]*$/
export function checkXrp(net: XrpNet, input: string): AddressCheck {
  const text = input.trim()
  const long = text.startsWith(net.start.at(-1)!)
  if (!long && !text.startsWith('r')) return { problem: 'prefix' }
  if (!ALPHABET.test(text)) return { problem: 'character' }
  if (long ? text.length !== 47 : text.length < 25 || text.length > 35) return { problem: 'length' }
  if (!long) {
    const bytes = open(text, 21)
    if (!bytes || bytes[0] !== 0) return { problem: 'checksum' }
    // Nobody has the keys of the accounts zero and one.
    return bytes.slice(0, -1).every((b) => b === 0) && bytes.at(-1)! < 2 ? { problem: 'zero' } : { address: text }
  }
  // Two bytes for the network, the account, one byte that says whether there is a tag, and the tag in eight bytes.
  const bytes = open(text, 31)
  const tagged = bytes?.[22]
  if (!bytes || bytes[0] !== net.long[0] || bytes[1] !== net.long[1] || !(tagged === 0 || tagged === 1) || bytes.slice(27).some((b) => b) || (!tagged && bytes.slice(23).some((b) => b))) return { problem: 'checksum' }
  const { address, problem } = checkXrp(net, formatAccount(bytes.slice(2, 22)))
  return !address ? { problem: problem! } : { address, ...(tagged ? { memo: String(new DataView(bytes.buffer, bytes.byteOffset).getUint32(23, true)) } : {}) }
}

export const parseTag = (text: string): number | undefined => {
  if (!text) return undefined
  if (!/^(0|[1-9]\d{0,9})$/.test(text) || Number(text) > 0xffff_ffff) throw new Error('Not a destination tag')
  return Number(text)
}
