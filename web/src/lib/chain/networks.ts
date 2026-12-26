import type { Address as EvmAddress } from 'viem'
import data from '../../../../shared/networks.json' with { type: 'json' }

/** Networks of one family share addresses, transactions and code. */
export type Family = 'evm' | 'tron' | 'solana' | 'bitcoin' | 'bitcoin-testnet' | 'litecoin' | 'dogecoin' | 'dogecoin-testnet' | 'xrp' | 'xrp-testnet' | 'sui' | 'sui-testnet' | 'ton' | 'ton-testnet'

/** `network` names the EVM network on which the price feed of a coin from another family lives. */
export type Feed = { network?: string; address: EvmAddress; description: string; maxAgeSeconds: number }
export type Token = { symbol: string; name: string; decimals: number; address: string; usdFeed: Feed | null; custom?: boolean
  /** The Solana program that runs the token, when it is not the usual one. On TON, how the accounts of the token are made. */
  program?: string
}
export type Network = {
  id: string; family: Family; chainId: number; name: string; testnet: boolean; rpc: string[]
  /** Lists the transfers of an address, for networks whose own servers cannot. */
  history?: string[]
  /** True when those servers keep only the last days. */
  shortHistory?: boolean
  /** True when the app stores what it has seen, so that every transaction is asked for only once. */
  keepsHistory?: boolean
  /** Seconds between two questions about a transaction that waits, when blocks are slow. */
  pace?: number
  /** Seconds until a transfer is usually recorded, on networks without a choice of speeds. Only the Android app counts them down. */
  usual?: number
  /** The first block, which proves which network of Solana, Bitcoin, Litecoin, Dogecoin, Sui or TON a server is on. */
  genesis?: string
  l1FeeOracle: EvmAddress | null; etherscanFree: boolean
  native: { name: string; symbol: string; decimals: number; usdFeed: Feed | null }
  explorer: { name: string; address: string; transaction: string }
  tokens: Token[]
}
export const NETWORKS = data.networks as Network[]
export const MULTICALL = data.multicall3 as EvmAddress
export const networkById = (id: string) => NETWORKS.find((n) => n.id === id)
export const networkByChain = (chainId: number) => NETWORKS.find((n) => n.chainId === chainId)
/** An asset is "native" or the address of a token contract. */
export type AssetId = string
export const transactionUrl = (n: Network, hash: string) => n.explorer.transaction.replace('{hash}', hash)
export const addressUrl = (n: Network, address: string) => n.explorer.address.replace('{address}', address)
