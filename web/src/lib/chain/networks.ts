import type { Address } from 'viem'
import data from '../../../../shared/networks.json'

export type Feed = { address: Address; description: string; maxAgeSeconds: number }
export type Token = { symbol: string; name: string; decimals: number; address: Address; usdFeed: Feed | null; custom?: boolean }
export type Network = {
  id: string; chainId: number; name: string; testnet: boolean; rpc: string[]; l1FeeOracle: Address | null; etherscanFree: boolean
  native: { name: string; symbol: string; decimals: number; usdFeed: Feed | null }
  explorer: { name: string; address: string; transaction: string }
  tokens: Token[]
}
export const NETWORKS = data.networks as Network[]
export const MULTICALL = data.multicall3 as Address
export const networkById = (id: string) => NETWORKS.find((n) => n.id === id)
export const networkByChain = (chainId: number) => NETWORKS.find((n) => n.chainId === chainId)
/** An asset is "native" or a token contract. */
export type AssetId = 'native' | Address
export const transactionUrl = (n: Network, hash: string) => n.explorer.transaction.replace('{hash}', hash)
export const addressUrl = (n: Network, address: string) => n.explorer.address.replace('{address}', address)
