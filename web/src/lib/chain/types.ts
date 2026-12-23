// The contract that every kind of blockchain fulfils. Screens and state know only these types.
import type { AssetId, Network, Token } from './networks'

/** An address that `ChainKind.check` accepted, in the one form the app shows. */
export type Address = string
export type AddressProblem = 'prefix' | 'short' | 'long' | 'character' | 'checksum' | 'zero'
export type AddressCheck = { address: Address; problem?: undefined } | { address?: undefined; problem: AddressProblem; count?: number }

export type Holding = { network: Network; asset: AssetId; symbol: string; name: string; decimals: number; balance: bigint; price: bigint | null; custom?: boolean }
export type TokenProblem = 'none' | 'known' | 'impostor'
export type FoundToken = { token: Token; problem: TokenProblem }

export type TransferProblem = 'token-contract' | 'amount' | 'balance' | 'gas' | 'rejected'
export class TransferError extends Error {
  readonly problem: TransferProblem
  constructor(problem: TransferProblem, cause?: unknown) { super(problem, { cause }); this.name = 'TransferError'; this.problem = problem }
}
/** What a transaction does, read from its bytes. */
export type Transfer = { to: Address; asset: AssetId; amount: bigint }
/** `unsigned` is the text form of the bytes to sign. `maxFee` is in the smallest unit of the network's own coin. */
export type Prepared = { unsigned: string; transfer: Transfer; maxFee: bigint }
export type TransferRequest = { from: Address; to: Address; holding: Holding; native: Holding; amount: bigint | 'all' }

export type Outcome = { status: 'pending' } | { status: 'success' | 'failed'; fee: bigint }
/** The network answered, and will certainly not carry out this transaction. After any other error it may still arrive. */
export class Refused extends Error {
  override name = 'Refused'
}

export type HistoryItem = {
  hash: string; networkId: string; direction: 'in' | 'out' | 'self'; other: Address; asset: AssetId; symbol: string; decimals: number; amount: string; time: number; status: 'pending' | 'success' | 'failed'; fee?: string
}
export type HistoryProblem = 'key' | 'plan' | 'limit' | 'offline'
export type HistoryPage = { items: HistoryItem[]; hidden: number; problem?: HistoryProblem }

/** One network, through a server that has proven it serves that network. */
export interface Chain {
  /** The network's own coin first, then every token. It fails rather than show a balance that was not read. */
  holdings(owner: Address, custom: Token[]): Promise<Holding[]>
  /** Reads a token contract the user pasted. Names are untrusted text. */
  lookup(contract: Address): Promise<FoundToken | null>
  /** Builds a transfer on this device, and reads it back from its bytes. */
  prepare(request: TransferRequest): Promise<Prepared>
  /** Throws `Refused` when the transaction can never arrive. */
  broadcast(signed: string): Promise<void>
  outcome(hash: string): Promise<Outcome>
}

/** What is the same on every network of one family, and needs no server. */
export interface ChainKind {
  check(text: string): AddressCheck
  /** A QR code can hold a bare address or a payment link. Anything beyond the address is ignored. */
  fromScan(text: string): AddressCheck
  /** Accepts only transfers that this wallet makes itself. */
  read(unsigned: string): Transfer
  /** Confirms that the vault signed these bytes with this account. Returns the transaction's ID. */
  verify(unsigned: string, signed: string, from: Address): Promise<string>
  open(network: Network, url?: string): Promise<Chain>
}
