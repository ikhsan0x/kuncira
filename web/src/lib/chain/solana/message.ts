// Writes and reads the two kinds of Solana message this wallet makes: a transfer of SOL, and a transfer of a token.
import { ed25519 } from '@noble/curves/ed25519.js'
import { base58, base64 } from '@scure/base'
import { bytesToHex, type Hex, hexToBytes } from 'viem'
import { fromLittleEndian, join, littleEndian, same } from '../bytes'
import type { Address, Transfer } from '../types'
import { ASSOCIATED, COMPUTE, fromBytes, SYSTEM, toBytes, TOKEN, TOKEN_2022, tokenAccount } from './address'

type Role = { signer: boolean; writable: boolean }
type Instruction = { program: Address; accounts: ({ address: Address } & Role)[]; data: Uint8Array }

export type SolanaTransaction = {
  owner: Address; transfer: Transfer
  /** Only for tokens. */
  decimals?: number; program?: Address
  /** The most work the transaction may cause, and the extra price for each unit of it in millionths of a lamport. */
  units: number; unitPrice: bigint
  /** A recent block. The network accepts the transaction only for a short time after it. */
  blockhash: string
}

const writable = (address: Address, signer = false) => ({ address, signer, writable: true })
const readonly = (address: Address, signer = false) => ({ address, signer, writable: false })

function instructions(tx: SolanaTransaction): Instruction[] {
  const { owner, transfer: { to, asset, amount } } = tx
  const budget = [
    { program: COMPUTE, accounts: [], data: join([Uint8Array.of(2), littleEndian(BigInt(tx.units), 4)]) },
    { program: COMPUTE, accounts: [], data: join([Uint8Array.of(3), littleEndian(tx.unitPrice, 8)]) },
  ]
  if (asset === 'native') return [...budget, { program: SYSTEM, accounts: [writable(owner, true), writable(to)], data: join([littleEndian(2n, 4), littleEndian(amount, 8)]) }]
  const program = tx.program ?? TOKEN
  if (tx.decimals === undefined || ![TOKEN, TOKEN_2022].includes(program)) throw new Error('Unsupported token')
  const [from, into] = [tokenAccount(owner, asset, program), tokenAccount(to, asset, program)]
  return [
    ...budget,
    // Opens the recipient's token account if there is none. It also names the recipient, and the network then checks that the account is theirs.
    { program: ASSOCIATED, accounts: [writable(owner, true), writable(into), readonly(to), readonly(asset), readonly(SYSTEM), readonly(program)], data: Uint8Array.of(1) },
    { program, accounts: [writable(from), readonly(asset), writable(into), readonly(owner, true)], data: join([Uint8Array.of(12), littleEndian(amount, 8), Uint8Array.of(tx.decimals)]) },
  ]
}

const compact = (n: number): Uint8Array => {
  const out: number[] = []
  do { out.push((n & 127) | (n > 127 ? 128 : 0)); n >>= 7 } while (n)
  return Uint8Array.from(out)
}
/** The order that Solana's own library uses: letters without regard to case first, then small before capital. */
const byText = (a: string, b: string) => {
  const [x, y] = [a.toLowerCase(), b.toLowerCase()]
  return x < y ? -1 : x > y ? 1 : a > b ? -1 : a < b ? 1 : 0
}

export function encodeMessage(tx: SolanaTransaction): Hex {
  const list = instructions(tx)
  const roles = new Map<Address, Role>([[tx.owner, { signer: true, writable: true }]])
  const add = (address: Address, role: Role) => { const known = roles.get(address); roles.set(address, { signer: role.signer || !!known?.signer, writable: role.writable || !!known?.writable }) }
  for (const i of list) { add(i.program, { signer: false, writable: false }); for (const a of i.accounts) add(a.address, a) }
  const rank = ([address, r]: [Address, Role]) => (address === tx.owner ? 0 : (r.signer ? 1 : 3) + (r.writable ? 0 : 1))
  const accounts = [...roles].sort((a, b) => rank(a) - rank(b) || byText(a[0], b[0]))
  const count = (test: (r: Role) => boolean) => accounts.filter(([, r]) => test(r)).length
  const index = (address: Address) => accounts.findIndex(([a]) => a === address)
  return bytesToHex(join([
    Uint8Array.of(count((r) => r.signer), count((r) => r.signer && !r.writable), count((r) => !r.signer && !r.writable)),
    compact(accounts.length), ...accounts.map(([a]) => toBytes(a)), toBytes(tx.blockhash),
    compact(list.length), ...list.flatMap((i) => [Uint8Array.of(index(i.program)), compact(i.accounts.length), Uint8Array.from(i.accounts, (a) => index(a.address)), compact(i.data.length), i.data]),
  ]))
}

/** Reads the bytes back. It fails unless writing the result gives the same bytes again. */
export function decodeMessage(unsigned: Hex): SolanaTransaction {
  const data = hexToBytes(unsigned)
  let at = 3 // the counts of the header follow from the rest
  const take = (size: number) => { if (at + size > data.length) throw new Error('Truncated'); return data.slice(at, (at += size)) }
  // Every list in our own messages is shorter than 128.
  const count = () => { const n = take(1)[0]!; if (n > 127) throw new Error('Unsupported transaction'); return n }
  const accounts = Array.from({ length: count() }, () => fromBytes(take(32)))
  const blockhash = fromBytes(take(32))
  const list = Array.from({ length: count() }, () => ({ program: accounts[count()], accounts: Array.from(take(count()), (i) => accounts[i]), data: take(count()) }))
  const [limit, price, ...rest] = list
  const last = rest.at(-1)
  if (!limit || !price || !last || limit.data.length !== 5 || price.data.length !== 9 || !accounts[0]) throw new Error('Unsupported transaction')
  const common = { owner: accounts[0], units: Number(fromLittleEndian(limit.data.slice(1))), unitPrice: fromLittleEndian(price.data.slice(1)), blockhash }
  let tx: SolanaTransaction
  if (last.program === SYSTEM && last.data.length === 12 && last.accounts[1]) {
    tx = { ...common, transfer: { to: last.accounts[1], asset: 'native', amount: fromLittleEndian(last.data.slice(4)) } }
  } else {
    const [to, asset] = [rest[0]?.accounts[2], rest[0]?.accounts[3]]
    if (last.data.length !== 10 || !to || !asset || !last.program) throw new Error('Unsupported transaction')
    tx = { ...common, transfer: { to, asset, amount: fromLittleEndian(last.data.slice(1, 9)) }, decimals: last.data[9]!, program: last.program }
  }
  if (encodeMessage(tx) !== unsigned) throw new Error('Unsupported transaction')
  return tx
}

/** One signature and the message, as servers accept them. */
export const attachSignature = (unsigned: Hex, signature: Uint8Array): string => base64.encode(join([Uint8Array.of(1), signature, hexToBytes(unsigned)]))

/** Confirms that the vault signed the same bytes with the right key. Returns the transaction's ID. */
export async function verifySigned(unsigned: Hex, signed: string, from: Address): Promise<string> {
  const data = base64.decode(signed)
  const [signature, message] = [data.slice(1, 65), data.slice(65)]
  if (data[0] !== 1 || !same(message, hexToBytes(unsigned))) throw new Error('The signed transaction differs')
  if (!ed25519.verify(signature, message, toBytes(from))) throw new Error('Signed by the wrong account')
  return base58.encode(signature)
}
