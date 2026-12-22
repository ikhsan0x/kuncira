import { type Address, getAddress, isAddress } from 'viem'
import { depthsOf } from './account-key'

export type AddressProblem = 'prefix' | 'short' | 'long' | 'character' | 'checksum' | 'zero'
export type AddressCheck = { address: Address; problem?: undefined } | { address?: undefined; problem: AddressProblem; count?: number }

export function checkAddress(input: string): AddressCheck {
  const text = input.trim()
  if (!text.startsWith('0x')) return { problem: 'prefix' }
  const body = text.slice(2)
  if (!/^[0-9a-fA-F]*$/.test(body)) return { problem: 'character' }
  if (body.length < 40) return { problem: 'short', count: 40 - body.length }
  if (body.length > 40) return { problem: 'long', count: body.length - 40 }
  if (/^0+$/.test(body)) return { problem: 'zero' }
  const lower = body === body.toLowerCase()
  if (!lower && !isAddress(text, { strict: true })) return { problem: 'checksum' }
  return { address: getAddress(text.toLowerCase()) }
}
/** A QR code can hold a bare address or an EIP-681 link. Anything beyond the address is ignored. */
export const addressFromScan = (text: string) => checkAddress(text.trim().replace(/^ethereum:(pay-)?/i, '').split(/[@/?]/)[0] ?? '')
export const shortAddress = (a: string) => `${a.slice(0, 6)}…${a.slice(-4)}`
export const addressGroups = (a: string) => [a.slice(0, 6), ...(a.slice(6).match(/.{1,4}/g) ?? [])]
export { depthsOf }
