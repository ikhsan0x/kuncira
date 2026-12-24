// The contract that every kind of blockchain fulfils. Screens and state know only these types.
import type { AssetId, Feed, Network, Token } from './networks'

/** What an account is on a network: its address, or on networks like Bitcoin the public key that all its addresses come from. */
export type Owner = string
/** An address that `ChainKind.check` accepted, in the one form the app shows. */
export type Address = string
export type AddressProblem = 'prefix' | 'short' | 'long' | 'character' | 'checksum' | 'zero' | 'length'
export type AddressCheck = { address: Address; memo?: string; problem?: undefined } | { address?: undefined; problem: AddressProblem; count?: number }

export type Holding = { network: Network; asset: AssetId; symbol: string; name: string; decimals: number; balance: bigint; price: bigint | null; /** A part of the balance that the network keeps as long as the account exists. */ locked?: bigint; custom?: boolean; program?: string }
/** `unsupported` tokens take a part of every transfer, or limit who can move them. */
export type TokenProblem = 'none' | 'known' | 'impostor' | 'unsupported'
export type FoundToken = { token: Token; problem: TokenProblem }

export type TransferProblem = 'token-contract' | 'amount' | 'balance' | 'gas' | 'rejected' | 'expired' | 'self' | 'contract' | 'invalid' | 'frozen' | 'waiting' | 'busy' | 'min-send' | 'min-new' | 'min-left' | 'reserve' | 'tag' | 'refusal'
  /** For calls of contracts: no server can try them out, the trials do not agree, the target is no contract, somebody who is no contract would get permission, or what happens cannot be shown. */
  | 'untried' | 'differs' | 'no-contract' | 'stranger' | 'unclear'
export class TransferError extends Error {
  readonly problem: TransferProblem
  /** The smallest amount that the network allows, for the problems that start with `min`. For `reserve`, what it keeps. */
  readonly least: bigint
  constructor(problem: TransferProblem, cause?: unknown, least = 0n) { super(problem, { cause }); this.name = 'TransferError'; this.problem = problem; this.least = least }
}
/** What a transaction does, read from its bytes. */
export type Transfer = { to: Address; asset: AssetId; amount: bigint; memo?: string }
/** What the user should know about the recipient. The first three explain why the fee is higher than usual. */
export type Note = 'activation' | 'first-token' | 'token-account' | 'unused' | 'waiting' | 'refund' | 'memo' | 'new-account'
export type Prepared = {
  /** The bytes to sign, in the text form of the family. */
  unsigned: string; transfer: Transfer
  /** In the smallest unit of the network's own coin. */
  maxFee: bigint
  /** When the network stops accepting the transaction, by its own clock: milliseconds on TRON and TON, the number of a block on Solana and the XRP Ledger, and of a day on Sui. */
  expires?: number
  /** This device's time after which the review is too old, so that a wrong clock on either side does no harm. */
  stale?: number
  notes?: Note[]
}
/** A call of a contract, on networks where apps can ask for one. */
export type Call = { to: Address; value: bigint; data: `0x${string}` }
export type AssetInfo = { symbol: string; name: string; /** Null for things that are counted one by one. */ decimals: number | null; problem: TokenProblem | 'nameless' }
/** What the account has more or less of afterwards. An `id` means one certain NFT. */
export type Change = { asset: AssetId; id?: bigint; amount: bigint; info: AssetInfo }
export type PermitKind = 'token' | 'nft' | 'all' | 'permit2'
/** Somebody may take something from then on: an amount of a token, one NFT, or everything of a collection. `permit2` is a contract that many apps share. */
export type Permission = { kind: PermitKind; asset: AssetId; spender: Address; amount: bigint; id?: bigint
  /** In seconds, for permissions that end by themselves. */
  until?: number
}
export type Effects = { /** The trial changed nothing that it could measure. */ quiet: boolean; changes: Change[]; permissions: (Permission & { info: AssetInfo; /** What the account has of it now. */ balance: bigint })[] }
export type PreparedCall = { unsigned: string; call: Call; maxFee: bigint; effects: Effects; /** This device's time after which the trial is too old. */ stale: number }
export type CallRequest = Call & { from: Owner; native: Holding; custom: Token[] }

/** How soon a transaction should be carried out, on networks where a higher fee is faster. */
export type Speed = 'slow' | 'normal' | 'fast'
export type TransferRequest = { from: Owner; to: Address; holding: Holding; native: Holding; amount: bigint | 'all'; speed?: Speed
  /** Transactions of this account that still wait, so that their coins are not spent a second time. */
  pending?: string[]
  /** A text for the recipient, on networks that have it. */
  memo?: string
}

export type Outcome = { status: 'pending' } | { status: 'success' | 'failed'; fee: bigint }
/** The network answered, and will certainly not carry out this transaction. After any other error it may still arrive. */
export class Refused extends Error {
  override name = 'Refused'
}

export type HistoryItem = {
  hash: string; networkId: string; direction: 'in' | 'out' | 'self'; other: Address; asset: AssetId; symbol: string; decimals: number; amount: string; time: number; status: 'pending' | 'success' | 'failed'; fee?: string; expires?: number; memo?: string
  /** What an app asked for, when it was no transfer. `other` is the contract, or who got the permission. */
  act?: 'call' | 'approve' | 'revoke'
}
export type HistoryProblem = 'key' | 'plan' | 'limit' | 'offline'
export type HistoryPage = { items: HistoryItem[]; hidden: number; problem?: HistoryProblem }

/** One network, through a server that has proven it serves that network. */
export interface Chain {
  /** The network's own coin first, then every token. It fails rather than show a balance that was not read. */
  holdings(owner: Owner, custom: Token[]): Promise<Holding[]>
  /** The number of the first address that was never used, for networks where it changes. Known after `holdings`. */
  next?(owner: Owner): number | undefined
  /** Reads a token contract the user pasted. Names are untrusted text. */
  lookup(contract: Address): Promise<FoundToken | null>
  /** Builds a transfer on this device, and reads it back from its bytes. */
  prepare(request: TransferRequest): Promise<Prepared>
  /** Builds a call of a contract, and tries it out on the servers without sending it. */
  prepareCall?(request: CallRequest): Promise<PreparedCall>
  /** What these permissions allow now. Zero when they are used up, over or taken back. */
  permissions?(owner: Owner, list: Permission[]): Promise<bigint[]>
  /** True when every server that answers knows a contract at this address. */
  isContract?(address: Address): Promise<boolean>
  /** Refers to a newer block, for networks where a transaction is valid for less than a minute. Nothing else changes. */
  renew?(prepared: Prepared): Promise<Prepared>
  /** Throws `Refused` when the transaction can never arrive. */
  broadcast(signed: string): Promise<void>
  /** TON finds a transfer only among those of its `owner`. With `expires`, a transaction that never arrived counts as failed some time after that moment. */
  outcome(sent: Pick<HistoryItem, 'hash' | 'time' | 'expires'> & { owner?: Owner }): Promise<Outcome>
  /** Transfers of this address, for families that need no Etherscan. */
  history?(owner: Owner, custom: Token[], stored?: (hash: string) => boolean): Promise<HistoryPage>
  /** Reads Chainlink price feeds on this network. A feed without a fresh price gives null. */
  prices?(feeds: Feed[]): Promise<(bigint | null)[]>
}

/** What is the same on every network of one family, and needs no server. */
export interface ChainKind {
  /** The family's name, and how its addresses begin. */
  name: string; start: string
  check(text: string): AddressCheck
  /** A QR code can hold a bare address or a payment link. Anything beyond the address and the memo is ignored. */
  fromScan(text: string): AddressCheck
  /** Accepts only transfers that this wallet makes itself. */
  read(unsigned: string, owner: Owner): Transfer
  /** Confirms that the vault signed these bytes with this account. Returns the transaction's ID. */
  verify(unsigned: string, signed: string, from: Owner): Promise<string>
  /** The contract of a token, where it does not look like an address of an account. */
  contract?(text: string): AddressCheck
  /** The longest memo in bytes, for networks where a transfer can carry one. */
  memo?: number
  /** True when the memo is a number, which exchanges call a destination tag. */
  tag?: true
  /** For networks that write one address in several ways. */
  same?(a: Address, b: Address): boolean
  /** The choice of speeds, with the minutes that each usually takes. */
  speeds?: Record<Speed, number>
  /** For networks where an account has many addresses: one of them, and whether an address is among the first `count`. */
  receive?(owner: Owner, index: number): Address
  owns?(owner: Owner, address: Address, count: number): boolean
  open(network: Network, url?: string): Promise<Chain>
}
