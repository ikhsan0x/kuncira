// One Solana network through the JSON-RPC interface of its nodes.
import { base64 } from '@scure/base'
import { type Hex, hexToBytes } from 'viem'
import { fromLittleEndian } from '../bytes'
import { WrongNetwork } from '../endpoint'
import type { Network, Token } from '../networks'
import { type Json, Servers, serversFor, whole } from '../servers'
import { describeToken } from '../token-info'
import { type Address, type Chain, type Holding, type Note, type Prepared, Refused, TransferError, type TransferRequest } from '../types'
import { fromBytes, metadataAccount, onCurve, SYSTEM, TOKEN, TOKEN_2022, tokenAccount } from './address'
import { readHistory } from './history'
import { attachSignature, decodeMessage, encodeMessage } from './message'

/** The review is prepared again after this time, because fees move. The block reference is renewed much more often. */
const LIFETIME = 10 * 60_000
/** A transaction that never arrived is given up this long after it was sent. The network forgets its block after about half a minute. */
const PATIENCE = 3 * 60_000
/** Extra pay for each unit of work, in millionths of a lamport. The floor costs next to nothing and helps on a busy network. */
const [PRICE_FLOOR, PRICE_CEILING] = [50_000n, 1_000_000n]
const MAX_UNITS = 200_000

const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const list = (value: unknown): unknown[] => (Array.isArray(value) ? value : [])
const confirmed = { commitment: 'confirmed' }

/** An answer about the transaction itself. Any other error is a problem of the server, so another one may still answer. */
const verdict = (error: Json) => [-32002, -32003].includes(Number(error.code)) && object(error.data).err !== 'BlockhashNotFound'

export type Call = (method: string, ...params: unknown[]) => Promise<unknown>
export const solanaServers = (network: Network, urls: string[]) => serversFor(`${network.id} ${network.genesis}`, urls, () => new Servers(urls, async (ask) => {
  if ((await ask('', { jsonrpc: '2.0', id: 1, method: 'getGenesisHash', params: [] })).result !== network.genesis) throw new WrongNetwork(`Not ${network.name}`)
}, ({ error }) => (error && !verdict(object(error)) ? object(error).message ?? 'Unknown error' : undefined)))
export const caller = (servers: Servers): Call => async (method, ...params) => {
  const { result, error } = await servers.ask('', { jsonrpc: '2.0', id: 1, method, params })
  if (error) throw new Refused(reason(object(error)))
  return result
}
/** Names the cause of a refusal, for example "InsufficientFundsForFee". */
const reason = (error: Json): string => {
  const { err } = object(error.data)
  return (typeof err === 'string' ? err : err ? JSON.stringify(err) : String(error.message)).slice(0, 160)
}

type Account = { owner: Address; lamports: bigint; data: Uint8Array } | null
const account = (value: unknown): Account => {
  if (value === null) return null
  const a = object(value)
  return { owner: String(a.owner), lamports: whole(a.lamports), data: base64.decode(String(list(a.data)[0])) }
}
/** The amount in a token account, or null when this is not an account of that token and owner. */
function tokenAmount(a: Account, mint: Address, owner: Address): bigint | null {
  if (!a || ![TOKEN, TOKEN_2022].includes(a.owner) || a.data.length < 165) return null
  return fromBytes(a.data.slice(0, 32)) === mint && fromBytes(a.data.slice(32, 64)) === owner ? fromLittleEndian(a.data.slice(64, 72)) : null
}

/** `call` asks the servers one after another, and `each` holds every server on its own. */
export function openSolana(network: Network, call: Call, each: Call[]): Chain {
  const accounts = async (addresses: Address[]) => {
    const values = list(object(await call('getMultipleAccounts', addresses, { ...confirmed, encoding: 'base64' })).value)
    if (values.length !== addresses.length) throw new Error('The answer makes no sense')
    return values.map(account)
  }
  const latest = async () => {
    const { blockhash, lastValidBlockHeight } = object(object(await call('getLatestBlockhash', confirmed)).value)
    return { blockhash: String(blockhash), expires: Number(whole(lastValidBlockHeight)) }
  }
  const rent = async (size: number) => whole(await call('getMinimumBalanceForRentExemption', size))
  const programOf = (t: Token) => t.program ?? TOKEN

  async function prepare({ from, to, holding, native, amount }: TransferRequest): Promise<Prepared> {
    const token = holding.asset === 'native' ? null : { mint: holding.asset, program: holding.program ?? TOKEN }
    if (token && to === token.mint) throw new TransferError('token-contract')
    let value = amount === 'all' ? holding.balance : amount
    if (value <= 0n) throw new TransferError('amount')
    if (value > holding.balance) throw new TransferError('balance')
    if (native.balance === 0n) throw new TransferError('gas')

    const into = token && tokenAccount(to, token.mint, token.program)
    const [[target, box = null], block, fees, least] = await Promise.all([
      accounts([to, ...(into ? [into] : [])]), latest(), call('getRecentPrioritizationFees', [from, into ?? to]), rent(0),
    ])
    if (target && target.owner !== SYSTEM) throw new TransferError('contract')
    // Addresses have no checksum. About half of all typing mistakes give one that no wallet can have.
    if (!target && !onCurve(to)) throw new TransferError('invalid')
    const recent = list(fees).map((f) => whole(object(f).prioritizationFee)).sort((a, b) => (a < b ? -1 : 1))
    const usual = recent[Math.floor(recent.length * 0.9)] ?? 0n
    const unitPrice = usual < PRICE_FLOOR ? PRICE_FLOOR : usual > PRICE_CEILING ? PRICE_CEILING : usual
    const build = (amount: bigint, units: number) => encodeMessage({ owner: from, transfer: { to, asset: holding.asset, amount }, units, unitPrice, blockhash: block.blockhash, ...(token ? { decimals: holding.decimals, program: token.program } : {}) })

    // A trial run on the server measures the work, and finds tokens that refuse to move.
    const run = into ? object(object(await call('simulateTransaction', attachSignature(build(value, MAX_UNITS), new Uint8Array(64)), {
      ...confirmed, encoding: 'base64', sigVerify: false, replaceRecentBlockhash: true, accounts: { encoding: 'base64', addresses: [into] },
    })).value) : {}
    const failed = JSON.stringify(run.err ?? null)
    // Error 17 of the token programs: the maker of the token froze one of the two accounts.
    if (failed !== 'null') throw new TransferError(/AccountNotFound|InsufficientFundsFor/.test(failed) ? 'gas' : /"Custom":17\b/.test(failed) ? 'frozen' : 'rejected')
    const units = token ? Math.min(MAX_UNITS, Math.ceil(Number(whole(run.unitsConsumed)) * 1.2) + 1000) : 1000
    const quoted = object(await call('getFeeForMessage', base64.encode(hexToBytes(build(value, units))), confirmed)).value
    if (quoted === null || quoted === undefined) throw new Error('The fee could not be read')
    // Opening a token account costs a deposit, which stays in that account.
    const deposit = into && !box ? account(list(run.accounts)[0] ?? null)?.lamports : 0n
    if (deposit === undefined) throw new Error('The deposit could not be read')
    const maxFee = whole(quoted) + (deposit ?? 0n)

    if (!token && amount === 'all') value = holding.balance - maxFee
    const left = native.balance - maxFee - (token ? 0n : value)
    if (value <= 0n || left < 0n) throw new TransferError('gas')
    // The network removes accounts that hold less than this, so it refuses transfers that would leave one.
    if (left > 0n && left < least) throw new TransferError('min-left', undefined, least)
    if (!token && (target?.lamports ?? 0n) + value < least) throw new TransferError('min-new', undefined, least)

    const unsigned = build(value, units)
    const read = decodeMessage(unsigned)
    if (read.owner !== from || read.transfer.to !== to || read.transfer.amount !== value || read.transfer.asset !== holding.asset) throw new Error('The transaction does not match the request')
    const notes: Note[] = [...(target ? [] : ['unused' as const]), ...(deposit ? ['token-account' as const] : [])]
    return { unsigned, transfer: read.transfer, maxFee, expires: block.expires, stale: Date.now() + LIFETIME, notes }
  }

  return {
    async holdings(owner, custom) {
      const tokens = [...network.tokens, ...custom]
      const [mine, ...boxes] = await accounts([owner, ...tokens.map((t) => tokenAccount(owner, t.address, programOf(t)))])
      return [
        { network, asset: 'native', symbol: network.native.symbol, name: network.native.name, decimals: network.native.decimals, balance: mine?.lamports ?? 0n, price: null },
        ...tokens.map((t, i): Holding => ({ network, asset: t.address, symbol: t.symbol, name: t.name, decimals: t.decimals, balance: tokenAmount(boxes[i] ?? null, t.address, owner) ?? 0n, price: null, custom: t.custom, program: t.program })),
      ]
    },
    async lookup(mint) {
      const values = list(object(await call('getMultipleAccounts', [mint, metadataAccount(mint)], { ...confirmed, encoding: 'jsonParsed' })).value).map(object)
      const [program, parsed] = [String(values[0]?.owner), object(object(values[0]?.data).parsed)]
      if (![TOKEN, TOKEN_2022].includes(program) || parsed.type !== 'mint') return null
      const info = object(parsed.info)
      const extensions = new Map(list(info.extensions).map(object).map((e) => [String(e.extension), object(e.state)]))
      const inside = extensions.get('tokenMetadata')
      const [name, symbol] = inside ? [String(inside.name), String(inside.symbol)] : readMetadata(values[1]?.data)
      const found = describeToken(network, mint, symbol || mint.slice(0, 4), name, Number(info.decimals), program === TOKEN ? undefined : program)
      const fee = extensions.get('transferFeeConfig')
      const charges = fee && [fee.newerTransferFee, fee.olderTransferFee].some((f) => Number(object(f).transferFeeBasisPoints) > 0)
      const blocked = charges || extensions.has('nonTransferable') || extensions.get('transferHook')?.programId || extensions.get('defaultAccountState')?.accountState === 'frozen'
      return found && blocked ? { ...found, problem: 'unsupported' } : found
    },
    prepare,
    async renew(prepared) {
      const block = await latest()
      const before = decodeMessage(prepared.unsigned as Hex)
      const unsigned = encodeMessage({ ...before, blockhash: block.blockhash })
      if (encodeMessage({ ...decodeMessage(unsigned), blockhash: before.blockhash }) !== prepared.unsigned) throw new Error('The transaction changed')
      return { ...prepared, unsigned, expires: block.expires }
    },
    async broadcast(signed) {
      // Some servers pass on everything without looking, and some fall behind. So all of them get it, and one that took it settles the matter.
      const results = await Promise.all(each.map((server) => server('sendTransaction', signed, { encoding: 'base64', preflightCommitment: 'confirmed' }).then(() => null, (e: Error) => e)))
      if (results.some((e) => !e || (e instanceof Refused && /AlreadyProcessed|already been processed/.test(e.message)))) return
      throw results.find((e) => !(e instanceof Refused)) ?? results[0]!
    },
    async outcome({ hash, expires, time }) {
      // Ask for the height first: whatever happened up to it must then be part of the second answer.
      const height = expires && Date.now() > time + PATIENCE ? whole(await call('getBlockHeight', confirmed)) : 0n
      const status = object(list(object(await call('getSignatureStatuses', [hash], { searchTransactionHistory: true })).value)[0])
      if (['confirmed', 'finalized'].includes(String(status.confirmationStatus))) {
        const meta = object(object(await call('getTransaction', hash, { ...confirmed, encoding: 'json', maxSupportedTransactionVersion: 1 })).meta)
        if (meta.fee === undefined) return { status: 'pending' } // known, but its details are not there yet
        const tokens = list(meta.postTokenBalances).length > 0
        // With a token, everything the sender's SOL lost is a cost: the fee, and the deposit for a new token account.
        const fee = tokens ? whole(list(meta.preBalances)[0]) - whole(list(meta.postBalances)[0]) : whole(meta.fee)
        return { status: status.err === null ? 'success' : 'failed', fee }
      }
      return expires && height > BigInt(expires) + 150n ? { status: 'failed', fee: 0n } : { status: 'pending' }
    },
    history: (owner, custom) => readHistory(each, network, owner, [...network.tokens, ...custom].map((t) => ({ ...t, account: tokenAccount(owner, t.address, programOf(t)) }))),
  }
}


/** Name and symbol from the metadata program: a kind, two keys, and then text with its length in front. */
function readMetadata(value: unknown): [name: string, symbol: string] {
  try {
    const data = base64.decode(String(list(value)[0]))
    let at = 65
    const next = () => { const size = Number(fromLittleEndian(data.slice(at, at + 4))); at += 4 + size; return new TextDecoder().decode(data.slice(at - size, at)).replace(/\0/g, '') }
    return [next(), next()]
  } catch { return ['', ''] }
}
