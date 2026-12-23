// TON writes one account in several ways. Inside, an account is always `workchain:hash`. People see the 48 characters with a checksum.
import { base64url } from '@scure/base'
import { bytesToHex, concat, hexToBytes } from 'viem'
import type { Family } from '../networks'
import type { Address, AddressCheck } from '../types'

export type TonNet = {
  family: Family; name: string
  /** Test addresses begin with other letters. */
  test: boolean
  /** A number inside every wallet and every transfer. It must differ between the networks, or a transfer of test coins could be repeated with real ones. */
  walletId: number
}
export const MAINNET: TonNet = { family: 'ton', name: 'TON', test: false, walletId: 698983191 }
export const TESTNET: TonNet = { family: 'ton-testnet', name: 'TON Testnet', test: true, walletId: 698983188 }

function crc16(data: Uint8Array): Uint8Array {
  let crc = 0
  for (const b of data) { crc ^= b << 8; for (let i = 0; i < 8; i++) crc = (crc & 0x8000 ? (crc << 1) ^ 0x1021 : crc << 1) & 0xffff }
  return Uint8Array.of(crc >> 8, crc & 255)
}
type Parsed = { account: string; bounce: boolean; test: boolean }
/** Null when the checksum is wrong, or when the account is not on the chain where wallets are. */
export function parseAddress(text: string): Parsed | null {
  if (!/^[A-Za-z0-9_-]{48}$/.test(text)) return null
  const bytes = base64url.decode(text)
  const [body, sum] = [bytes.subarray(0, 34), crc16(bytes.subarray(0, 34))]
  const kind = body[0]! & 0x7f
  if (bytes[34] !== sum[0] || bytes[35] !== sum[1] || (kind !== 0x11 && kind !== 0x51) || body[1] !== 0) return null
  return { account: `0:${bytesToHex(body.subarray(2)).slice(2)}`, bounce: kind === 0x11, test: body[0]! >= 0x80 }
}
/** `bounce` asks the network to send coins back when no contract is there to take them. Addresses of wallets are shown without it. */
export function formatAddress(net: TonNet, account: string, bounce = false): Address {
  const [chain, hash] = account.split(':') as [string, string]
  const body = concat([Uint8Array.of((bounce ? 0x11 : 0x51) | (net.test ? 0x80 : 0), Number(chain) & 255), hexToBytes(`0x${hash}`)])
  return base64url.encode(concat([body, crc16(body)]))
}
export const accountOf = (address: Address): string => { const a = parseAddress(address); if (!a) throw new Error('Not an address'); return a.account }

export function checkTon(net: TonNet, input: string): AddressCheck {
  // Two characters exist in two forms.
  const text = input.trim().replaceAll('+', '-').replaceAll('/', '_')
  if (!/^[A-Za-z0-9_-]*$/.test(text)) return { problem: 'character' }
  // Test coins are often sent to addresses in the form of the main network. The other way round is a mistake.
  if (!(net.test ? /^([UE]Q|0Q|kQ)/ : /^[UE]Q/).test(text)) return { problem: 'prefix' }
  if (text.length !== 48) return { problem: 'length' }
  return parseAddress(text) ? { address: text } : { problem: 'checksum' }
}
