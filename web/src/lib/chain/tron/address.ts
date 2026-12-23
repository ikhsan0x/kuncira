import { createBase58check } from '@scure/base'
import { type Hex, hexToBytes, sha256, toHex } from 'viem'
import type { Address, AddressCheck } from '../types'

const base58check = createBase58check((data) => sha256(data, 'bytes'))
const PREFIX = 0x41

/** The address of the 20 bytes that TRON shares with Ethereum. */
export const fromEvm = (address: Hex): Address => base58check.encode(Uint8Array.of(PREFIX, ...hexToBytes(address)))
export const fromBytes = (bytes: Uint8Array): Address => {
  if (bytes.length !== 21 || bytes[0] !== PREFIX) throw new Error('Not a TRON address')
  return base58check.encode(bytes)
}
export const toBytes = (address: Address): Uint8Array => base58check.decode(address)
/** The 20 bytes that contracts use. */
export const toEvm = (address: Address): Hex => toHex(toBytes(address).slice(1))

export function checkTron(input: string): AddressCheck {
  const text = input.trim()
  if (!text.startsWith('T')) return { problem: 'prefix' }
  if (!/^[1-9A-HJ-NP-Za-km-z]*$/.test(text)) return { problem: 'character' }
  if (text.length < 34) return { problem: 'short', count: 34 - text.length }
  if (text.length > 34) return { problem: 'long', count: text.length - 34 }
  try {
    const bytes = toBytes(text)
    const address = fromBytes(bytes)
    return bytes.slice(1).every((b) => b === 0) ? { problem: 'zero' } : { address }
  } catch { return { problem: 'checksum' } }
}
