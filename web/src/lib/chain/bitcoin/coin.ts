// What differs between Bitcoin and the networks that work like it, and the addresses of one account.
import { HDKey } from '@scure/bip32'
import { Address as Codec, OutScript, p2wpkh } from '@scure/btc-signer'
import type { Family } from '../networks'
import type { Address, AddressCheck, Speed } from '../types'

export type Coin = {
  family: Family; name: string
  /** How addresses begin, for the texts. */
  start: string
  /** The name in payment links. */
  scheme: string
  /** The number of the coin in the path of its keys: m/84'/type'/account'. */
  type: number
  network: { bech32: string; pubKeyHash: number; scriptHash: number; wif: number }
  /** The usual minutes from one block to the next. */
  minutes: number
  /** For each speed: the number of blocks to aim for, and the least fee in thousandths of the smallest unit for each virtual byte. */
  speeds: Record<Speed, [blocks: number, floor: number]>
  /** Nodes do not pass on outputs that are smaller than this for each byte that it takes to make and spend them. */
  dust: bigint
  /** Anything smaller is not worth its fee, and is often sent only to follow an account. It must not be below the limit for change. */
  smallest: bigint
}
const bitcoin = { scheme: 'bitcoin', minutes: 10, speeds: { slow: [144, 200], normal: [6, 500], fast: [2, 1000] }, dust: 3n, smallest: 1000n } satisfies Partial<Coin>
export const BITCOIN: Coin = { family: 'bitcoin', name: 'Bitcoin', start: 'bc1, 1, 3', type: 0, network: { bech32: 'bc', pubKeyHash: 0x00, scriptHash: 0x05, wif: 0x80 }, ...bitcoin }
export const TESTNET: Coin = { family: 'bitcoin-testnet', name: 'Bitcoin Testnet', start: 'tb1, m, n, 2', type: 1, network: { bech32: 'tb', pubKeyHash: 0x6f, scriptHash: 0xc4, wif: 0xef }, ...bitcoin }
/** Older Litecoin addresses can also begin with 3, exactly like those of Bitcoin. They are refused, because nobody could tell which of the two is meant. */
export const LITECOIN: Coin = {
  family: 'litecoin', name: 'Litecoin', start: 'ltc1, L, M', scheme: 'litecoin', type: 2, network: { bech32: 'ltc', pubKeyHash: 0x30, scriptHash: 0x32, wif: 0xb0 },
  minutes: 2.5, speeds: { slow: [24, 1000], normal: [6, 1500], fast: [2, 2500] }, dust: 30n, smallest: 3000n,
}

/** Receiving addresses are on branch 0, and change comes back on branch 1. */
export type Branch = 0 | 1
/** An account is its extended public key, which finds every address and can spend nothing. */
const branches = new Map<string, HDKey>()
const scripts = new Map<string, Uint8Array>()
export function publicKeyAt(owner: string, branch: Branch, index: number): Uint8Array {
  const id = `${owner}/${branch}`
  let node = branches.get(id)
  if (!node) branches.set(id, (node = HDKey.fromExtendedKey(owner).deriveChild(branch)))
  return node.deriveChild(index).publicKey!
}
export function scriptAt(owner: string, branch: Branch, index: number): Uint8Array {
  const id = `${owner}/${branch}/${index}`
  let script = scripts.get(id)
  if (!script) scripts.set(id, (script = p2wpkh(publicKeyAt(owner, branch, index)).script))
  return script
}
/** Forgets the public keys of a wallet that was locked. */
export function forgetKeys() { branches.clear(); scripts.clear(); own.clear() }

export const addressOf = (coin: Coin, script: Uint8Array): Address => Codec(coin.network).encode(OutScript.decode(script))
export const scriptOf = (coin: Coin, address: Address): Uint8Array => OutScript.encode(Codec(coin.network).decode(address))
export const addressAt = (coin: Coin, owner: string, branch: Branch, index: number): Address => addressOf(coin, scriptAt(owner, branch, index))

const own = new Map<string, { addresses: Set<Address>; count: number }>()
/** Whether an address is among the first `count` of either branch. */
export function ownsAddress(coin: Coin, owner: string, address: Address, count: number): boolean {
  const known = own.get(owner) ?? { addresses: new Set<Address>(), count: 0 }
  own.set(owner, known)
  for (; known.count < count; known.count++) for (const branch of [0, 1] as const) known.addresses.add(addressAt(coin, owner, branch, known.count))
  return known.addresses.has(address)
}

export function checkCoin(coin: Coin, input: string): AddressCheck {
  let text = input.trim()
  const modern = text.toLowerCase().startsWith(`${coin.network.bech32}1`)
  // Codes often hold these addresses in capitals, because that makes the code smaller. A mix is always a mistake.
  if (modern && text === text.toUpperCase()) text = text.toLowerCase()
  if (modern ? !/^[0-9a-z]+$/.test(text) : !/^[1-9A-HJ-NP-Za-km-z]*$/.test(text)) return { problem: text && !modern && !coin.start.split(', ').some((s) => text.startsWith(s)) ? 'prefix' : 'character' }
  if (!modern && !coin.start.split(', ').some((s) => text.startsWith(s))) return { problem: 'prefix' }
  if (modern ? text.length < coin.network.bech32.length + 40 : text.length < 26) return { problem: 'length' }
  try {
    const script = scriptOf(coin, text)
    // Newer kinds of address are refused until the wallet knows what they mean.
    return addressOf(coin, script) === text ? { address: text } : { problem: 'checksum' }
  } catch { return { problem: 'checksum' } }
}
