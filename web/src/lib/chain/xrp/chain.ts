// The XRP Ledger, through the interface that all of its servers share.
import { WrongNetwork } from '../endpoint'
import type { Network } from '../networks'
import { type Json, type Server, Servers, serversFor, whole } from '../servers'
import { type Address, type Chain, type HistoryItem, type Prepared, Refused, TransferError, type TransferRequest } from '../types'
import { parseTag } from './address'
import { decodePayment, encodePayment, hashOf } from './transaction'

/** A payment can be carried out within this many ledgers, which take about ten minutes. */
const VALID = 150
const LIFETIME = 3 * 60_000
/** A higher fee means that the network is overloaded, or that the server is dishonest. */
const MOST_FEE = 1_000_000n
/** Smaller payments from others are advertising. */
const SMALLEST = 10_000n
/** The ledger counts its seconds from the year 2000. */
const EPOCH = 946_684_800
const [NEEDS_TAG, NO_XRP] = [0x0002_0000, 0x0008_0000]

const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const number = (value: unknown): number => { if (!Number.isSafeInteger(value) || (value as number) < 0) throw new Error('Expected a whole number'); return value as number }
const drops = (value: unknown): bigint => { if (value === undefined || value === null) throw new Error('Expected an amount'); return whole(value) }
class Failure extends Error { override name = 'Failure' }
/** The answer to one question. Errors that the server names itself become a `Failure`. */
async function ask(server: Server, method: string, params: Json = {}): Promise<Json> {
  const result = object(object(JSON.parse(await server.text('', JSON.stringify({ method, params: [params] })))).result)
  if (result.error !== undefined || result.status !== 'success') throw new Failure(String(result.error ?? 'The answer makes no sense'), { cause: result })
  return result
}
const known = (name: string) => (e: unknown) => { if (e instanceof Failure && e.message === name) return null; throw e }

export const xrpServers = (network: Network, urls: string[]) => serversFor(network.id, urls, () => new Servers(urls, async (_, server) => {
  const state = object((await ask(server, 'server_state')).state)
  // The main network has the number 0, and the test network 1. Some servers leave out the first one, but only the main network has so many ledgers.
  const id = state.network_id ?? (number(object(state.validated_ledger).seq) > 100_000_000 ? 0 : undefined)
  if (id !== (network.testnet ? 1 : 0)) throw new WrongNetwork(`Not ${network.name}`)
}))

/** Whether a server has all of these ledgers. It names what it has like this: "32570-5000,5002-109181819". */
export const covers = (text: string, first: number, last: number) => text.split(',').some((part) => { const [from, to = from] = part.split('-').map(Number); return from! <= first && to! >= last })

type Account = { balance: bigint; sequence: number; owned: bigint; flags: number; pool: boolean }
async function account(server: Server, address: Address, ledger: 'current' | 'validated'): Promise<Account | null> {
  const found = await ask(server, 'account_info', { account: address, ledger_index: ledger }).catch(known('actNotFound'))
  if (!found) return null
  const a = object(found.account_data)
  if (a.Account !== address) throw new Error('The server shows another account')
  return { balance: drops(a.Balance), sequence: number(a.Sequence), owned: drops(a.OwnerCount), flags: number(a.Flags), pool: a.AMMID !== undefined }
}
/** The ledger keeps an amount in every account, and more for everything that the account owns there. */
async function rules(server: Server) {
  const ledger = object(object((await ask(server, 'server_state')).state).validated_ledger)
  return { index: number(ledger.seq), base: drops(ledger.reserve_base), more: drops(ledger.reserve_inc) }
}

export function openXrp(network: Network, servers: Servers): Chain {
  async function prepare({ from, to, amount, holding, pending = [], memo = '' }: TransferRequest): Promise<Prepared> {
    const tag = parseTag(memo)
    if (amount !== 'all' && amount <= 0n) throw new TransferError('amount')
    if (amount !== 'all' && amount > holding.balance) throw new TransferError('balance')
    if (from === to) throw new TransferError('self')
    // The next payment needs the next number, which is certain only after the last one is recorded.
    for (const hash of pending) if (!(await servers.every((s) => ask(s, 'tx', { transaction: hash }))).some((t) => !(t instanceof Error) && t.validated === true)) throw new TransferError('busy')

    const answers = await servers.every(async (server) => {
      const [mine, target, limits, fee] = await Promise.all([account(server, from, 'current'), account(server, to, 'validated'), rules(server), ask(server, 'fee')])
      return { mine, target, ...limits, open: drops(object(fee.drops).open_ledger_fee), least: drops(object(fee.drops).minimum_fee) }
    })
    const states = answers.filter((s): s is Exclude<typeof s, Error> => !(s instanceof Error))
    const first = states[0]
    if (!first) throw answers[0]!
    if (!first.mine) throw new TransferError('balance')
    const price = [first.open, first.least, 10n].reduce((a, b) => (a > b ? a : b))
    const fee = price + price / 2n
    if (fee > MOST_FEE) throw new TransferError('busy')
    const locked = first.base + first.mine.owned * first.more
    const free = first.mine.balance - locked - fee
    const value = amount === 'all' ? free : amount
    if (value <= 0n || value > free) throw new TransferError('reserve', undefined, locked)

    const { target } = first
    if (!target && value < first.base) throw new TransferError('min-new', undefined, first.base)
    if (target && target.flags & NEEDS_TAG && tag === undefined) throw new TransferError('tag')
    if (target && (target.pool || target.flags & NO_XRP)) throw new TransferError('refusal')
    // The lowest numbers that any server names. With higher ones, a dishonest server could keep this payment and pass it on after the user has sent it again.
    const sequence = Math.min(...states.map((s) => s.mine?.sequence ?? Infinity))
    const last = Math.min(...states.map((s) => s.index)) + VALID
    const payment = { account: from, to, amount: value, fee, sequence, last, ...(tag === undefined ? {} : { tag }) }
    const unsigned = encodePayment(payment)
    if (JSON.stringify(show(decodePayment(unsigned))) !== JSON.stringify(show(payment))) throw new Error('The transaction does not match the request')

    // The network tries the payment without carrying it out. Servers that cannot do that are skipped.
    const test = await servers.talk((server) => ask(server, 'simulate', { tx_json: {
      TransactionType: 'Payment', Flags: 0x8000_0000, Account: from, Destination: to, Amount: String(value), Fee: String(fee), Sequence: sequence, LastLedgerSequence: last, ...(tag === undefined ? {} : { DestinationTag: tag }),
    } })).catch(() => null)
    const code = String(test?.engine_result ?? 'tesSUCCESS')
    if (/^tecNO_DST/.test(code)) throw new TransferError('min-new', undefined, first.base)
    if (code === 'tecDST_TAG_NEEDED') throw new TransferError('tag')
    if (/^tec(UNFUNDED|INSUF)/.test(code)) throw new TransferError('reserve', undefined, locked)
    if (/^te[flr]/.test(code)) throw new TransferError('busy')
    if (code !== 'tesSUCCESS') throw new TransferError('refusal')
    return { unsigned, transfer: transferOf(payment), maxFee: fee, expires: last, stale: Date.now() + LIFETIME, notes: target ? [] : ['new-account'] }
  }

  return {
    async holdings(owner) {
      const { native } = network
      const [found, limits] = await servers.talk((server) => Promise.all([account(server, owner, 'validated'), rules(server)]))
      return [{ network, asset: 'native', symbol: native.symbol, name: native.name, decimals: native.decimals, balance: found?.balance ?? 0n, locked: limits.base + (found?.owned ?? 0n) * limits.more, price: null }]
    },
    lookup: async () => null,
    prepare,
    async broadcast(signed) {
      const verdicts = await Promise.all((await servers.every((server) => ask(server, 'submit', { tx_blob: signed, fail_hard: true }))).map((a) => {
        if (a instanceof Error) return a instanceof Failure && a.message === 'invalidTransaction' ? new Refused(a.message) : a
        const code = String(a.engine_result)
        if (code === 'tesSUCCESS' || code === 'terQUEUED' || code === 'tefALREADY') return null
        // With `fail_hard`, a server keeps and passes on nothing that it refuses. Other codes mean that it may try again later.
        return /^(tem|tef|tec|tel)/.test(code) ? new Refused(`${code}: ${String(a.engine_result_message)}`.slice(0, 160)) : new Error(code)
      }))
      if (verdicts.some((v) => v === null)) return
      // A used number can also mean that this very payment is already recorded.
      const hash = hashOf(signed)
      if (verdicts.some((v) => v!.message.startsWith('tefPAST_SEQ')) && (await servers.every((s) => ask(s, 'tx', { transaction: hash }))).some((t) => !(t instanceof Error))) return
      throw verdicts.find((v) => !(v instanceof Refused)) ?? verdicts[0]!
    },
    async outcome({ hash, expires }) {
      const answers = await servers.every(async (server) => {
        // Ask what the server has first. All of that must then be part of the second answer.
        const state = expires ? object((await ask(server, 'server_state')).state) : undefined
        const found = await ask(server, 'tx', { transaction: hash }).catch(known('txnNotFound'))
        return found ?? (state && covers(String(state.complete_ledgers), expires! - VALID, expires!) ? 'gone' : 'unknown')
      })
      const settled = answers.find((t) => typeof t === 'object' && !(t instanceof Error) && t.validated === true)
      if (settled && typeof settled === 'object' && !(settled instanceof Error)) return { status: object(settled.meta).TransactionResult === 'tesSUCCESS' ? 'success' : 'failed', fee: drops(settled.Fee) }
      return answers.every((t) => t === 'gone') ? { status: 'failed', fee: 0n } : { status: 'pending' }
    },
    async history(owner) {
      let page: Json
      try { page = await servers.talk((server) => ask(server, 'account_tx', { account: owner, limit: 50 })) } catch { return { items: [], hidden: 0, problem: 'offline' } }
      const items: HistoryItem[] = []
      let hidden = 0
      for (const entry of (Array.isArray(page.transactions) ? page.transactions : []).map(object)) {
        const [t, meta] = [object(entry.tx), object(entry.meta)]
        if (t.TransactionType !== 'Payment' || entry.validated !== true) continue
        const [paid, good] = [t.Account === owner, meta.TransactionResult === 'tesSUCCESS']
        // What arrived can be much less than what the payment names. Amounts of tokens are objects.
        const amount = good ? meta.delivered_amount : t.Amount
        if (typeof amount !== 'string' || !/^\d+$/.test(amount) || (!paid && t.Destination !== owner)) continue
        if (!paid && BigInt(amount) < SMALLEST) { hidden++; continue }
        items.push({
          hash: String(t.hash), networkId: network.id, direction: !paid ? 'in' : t.Destination === owner ? 'self' : 'out', other: String(paid ? t.Destination : t.Account), asset: 'native', symbol: network.native.symbol, decimals: network.native.decimals,
          amount, time: (number(t.date) + EPOCH) * 1000, status: good ? 'success' : 'failed', ...(paid ? { fee: drops(t.Fee).toString() } : {}), ...(paid && t.DestinationTag !== undefined ? { memo: String(t.DestinationTag) } : {}),
        })
      }
      return { items, hidden }
    },
  }
}
const show = (p: ReturnType<typeof decodePayment>) => [p.account, p.to, String(p.amount), String(p.fee), p.sequence, p.last, p.tag ?? null]
export const transferOf = (p: Pick<ReturnType<typeof decodePayment>, 'to' | 'amount' | 'tag'>) => ({ to: p.to, asset: 'native', amount: p.amount, ...(p.tag === undefined ? {} : { memo: String(p.tag) }) })
