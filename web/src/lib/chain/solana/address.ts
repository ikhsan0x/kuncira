import { ed25519 } from '@noble/curves/ed25519.js'
import { base58 } from '@scure/base'
import { sha256, stringToBytes } from 'viem'
import { join } from '../bytes'
import type { Address, AddressCheck } from '../types'

export const SYSTEM = '11111111111111111111111111111111'
export const COMPUTE = 'ComputeBudget111111111111111111111111111111'
export const TOKEN = 'TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA'
export const TOKEN_2022 = 'TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb'
export const ASSOCIATED = 'ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL'
export const METADATA = 'metaqbxxUerdq28cj1RbAWkYQm3ybzjb6a8bt518x1s'

export const toBytes = (address: Address): Uint8Array => {
  const bytes = base58.decode(address)
  if (bytes.length !== 32) throw new Error('Not a Solana address')
  return bytes
}
export const fromBytes = (bytes: Uint8Array): Address => {
  if (bytes.length !== 32) throw new Error('Not a Solana address')
  return base58.encode(bytes)
}

/** True for the address of a key pair. Programs own the addresses that are not on the curve. */
export function onCurve(address: Address): boolean {
  try { ed25519.Point.fromBytes(toBytes(address)); return true } catch { return false }
}

/** Solana addresses have no checksum, so a wrong letter can only be noticed when the length changes. */
export function checkSolana(input: string): AddressCheck {
  const text = input.trim()
  if (!/^[1-9A-HJ-NP-Za-km-z]*$/.test(text)) return { problem: 'character' }
  if (text.length < 32 || text.length > 44 || base58.decode(text).length !== 32) return { problem: 'length' }
  return text === SYSTEM ? { problem: 'zero' } : { address: text }
}

/** An address that belongs to a program, computed from its seeds. */
export function programAddress(seeds: Uint8Array[], program: Address): Address {
  for (let bump = 255; bump >= 0; bump--) {
    const address = fromBytes(sha256(join([...seeds, Uint8Array.of(bump), toBytes(program), stringToBytes('ProgramDerivedAddress')]), 'bytes'))
    if (!onCurve(address)) return address
  }
  throw new Error('No program address')
}
/** The account that holds one kind of token for one owner. */
export const tokenAccount = (owner: Address, mint: Address, program: Address) => programAddress([toBytes(owner), toBytes(program), toBytes(mint)], ASSOCIATED)
export const metadataAccount = (mint: Address) => programAddress([stringToBytes('metadata'), toBytes(METADATA), toBytes(mint)], METADATA)
