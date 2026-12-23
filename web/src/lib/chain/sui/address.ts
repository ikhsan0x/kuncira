// Addresses of Sui, and the names of its coins, which are longer than addresses.
import { blake2b } from '@noble/hashes/blake2.js'
import { base58 } from '@scure/base'
import { bytesToHex, type Hex, hexToBytes } from 'viem'
import { type Family, NETWORKS } from '../networks'
import type { Address, AddressCheck } from '../types'

/** Transfers that are paid from the balance of an address name the network by its first block. */
export const chainOf = (family: Family) => NETWORKS.find((n) => n.family === family)!.genesis!

export const hash = (...parts: Uint8Array[]) => blake2b(Uint8Array.of(...parts.flatMap((p) => [...p])), { dkLen: 32 })
export const toBytes = (address: Address): Uint8Array => { if (!/^0x[0-9a-f]{64}$/.test(address)) throw new Error('Not a Sui address'); return hexToBytes(address as Hex) }
export const fromBytes = (bytes: Uint8Array): Address => { if (bytes.length !== 32) throw new Error('Not a Sui address'); return bytesToHex(bytes) }
/** The byte 0 stands for Ed25519, the kind of key that this wallet uses. */
export const addressOfKey = (publicKey: Uint8Array): Address => fromBytes(hash(Uint8Array.of(0), publicKey))
export const digestBytes = (text: string): Uint8Array => { const bytes = base58.decode(text); if (bytes.length !== 32) throw new Error('Not a digest'); return bytes }

/** Sui addresses have no checksum, so a wrong letter can only be noticed when the length changes. */
export function checkSui(input: string): AddressCheck {
  const text = input.trim()
  if (!/^0x/i.test(text)) return { problem: 'prefix' }
  if (!/^0x[0-9a-f]*$/i.test(text)) return { problem: 'character' }
  if (text.length < 66) return { problem: 'short', count: 66 - text.length }
  if (text.length > 66) return { problem: 'long', count: text.length - 66 }
  // Short numbers belong to the system. Nobody has a key for them.
  return /^0x0{48}/i.test(text) ? { problem: 'zero' } : { address: text.toLowerCase() }
}

export const SUI = `0x${'2'.padStart(64, '0')}::sui::SUI`
/** The name of a coin in full. Coins with parameters, such as shares of a pool, are not supported. */
export function checkCoinType(input: string): AddressCheck {
  const parts = /^0x([0-9a-f]{1,64})::([A-Za-z]\w{0,60})::([A-Za-z]\w{0,60})$/i.exec(input.trim())
  return parts ? { address: `0x${parts[1]!.toLowerCase().padStart(64, '0')}::${parts[2]}::${parts[3]}` } : { problem: /::/.test(input) || !/^0x/i.test(input.trim()) ? 'character' : 'length' }
}
