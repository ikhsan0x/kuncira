import { evm } from './evm'
import type { Family, Network } from './networks'
import type { Address, AddressCheck, ChainKind } from './types'

export const KINDS: Record<Family, ChainKind> = { evm }
export const kindOf = (network: Network) => KINDS[network.family]
export const openChain = (network: Network, url?: string) => kindOf(network).open(network, url)

export const checkAddress = (network: Network, text: string): AddressCheck => kindOf(network).check(text)
export const shortAddress = (a: Address) => `${a.slice(0, 6)}…${a.slice(-4)}`
/** Groups of four characters, for comparing an address by eye. The "0x" of an EVM address stays with its first group. */
export function addressGroups(a: Address): string[] {
  const start = a.startsWith('0x') ? 6 : 0
  return [...(start ? [a.slice(0, start)] : []), ...(a.slice(start).match(/.{1,4}/g) ?? [])]
}
