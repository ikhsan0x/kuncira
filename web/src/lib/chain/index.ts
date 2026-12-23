import { bitcoin, bitcoinTestnet, litecoin } from './bitcoin'
import { forgetWallets } from './bitcoin/chain'
import { forgetKeys } from './bitcoin/coin'
import { dogecoin, dogecoinTestnet } from './dogecoin'
import { evm } from './evm'
import { type Family, type Feed, type Network, networkById, type Token } from './networks'
import { solana } from './solana'
import { sui, suiTestnet } from './sui'
import { ton, tonTestnet } from './ton'
import { tron } from './tron'
import { xrp, xrpTestnet } from './xrp'
import type { Address, AddressCheck, Chain, ChainKind, Holding, Owner } from './types'

export const KINDS: Record<Family, ChainKind> = { evm, tron, solana, bitcoin, 'bitcoin-testnet': bitcoinTestnet, litecoin, dogecoin, 'dogecoin-testnet': dogecoinTestnet, xrp, 'xrp-testnet': xrpTestnet, sui, 'sui-testnet': suiTestnet, ton, 'ton-testnet': tonTestnet }
export const kindOf = (network: Network) => KINDS[network.family]
export const openChain = (network: Network, url?: string) => kindOf(network).open(network, url)

/** Forgets what is known about the accounts of a wallet that was locked. */
export function forgetAccounts() { forgetWallets(); forgetKeys() }

export const checkAddress = (network: Network, text: string): AddressCheck => kindOf(network).check(text)
/** Checks the contract of a token. */
export const checkContract = (network: Network, text: string): AddressCheck => (kindOf(network).contract ?? kindOf(network).check)(text)
/** The kind of network that an address belongs to, when it is not this one. */
export const otherKind = (network: Network, text: string) => Object.values(KINDS).find((k) => k !== kindOf(network) && k.check(text).address)

export const shortAddress = (a: Address) => `${a.slice(0, 6)}…${a.slice(-4)}`
/** Groups of four characters, for comparing an address by eye. The "0x" of an EVM address stays with its first group. */
export function addressGroups(a: Address): string[] {
  const start = a.startsWith('0x') ? 6 : 0
  return [...(start ? [a.slice(0, start)] : []), ...(a.slice(start).match(/.{1,4}/g) ?? [])]
}

/** Balances with prices. Feeds can live on another network, and a missing price never hides a balance. */
export async function readBalances(chain: Chain, network: Network, owner: Owner, custom: Token[], open: (network: Network) => Promise<Chain>): Promise<Holding[]> {
  const feedOf = (asset: string) => (asset === 'native' ? network.native.usdFeed : network.tokens.find((t) => t.address === asset)?.usdFeed) ?? null
  const away = [network.native, ...network.tokens].map((c) => c.usdFeed).filter((f): f is Feed & { network: string } => !!f?.network)
  const prices = new Map<Feed, bigint | null>()
  const [holdings] = await Promise.all([
    chain.holdings(owner, custom),
    ...[...new Set(away.map((f) => f.network))].map(async (id) => {
      const [home, feeds] = [networkById(id), away.filter((f) => f.network === id)]
      if (home) try { (await (await open(home)).prices?.(feeds))?.forEach((p, i) => prices.set(feeds[i]!, p)) } catch { /* shown without a price */ }
    }),
  ])
  return holdings.map((h) => { const feed = feedOf(h.asset); return feed?.network ? { ...h, price: prices.get(feed) ?? null } : h })
}
