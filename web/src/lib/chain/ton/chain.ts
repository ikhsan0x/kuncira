// One TON network.
import type { Network, Token } from '../networks'
import { HttpError } from '../servers'
import { describeToken } from '../token-info'
import { type Chain, type Holding, type HistoryPage, type Note, type Outcome, type Prepared, Refused, TransferError, type TransferRequest } from '../types'
import { accountOf, formatAddress, type TonNet } from './address'
import { orderOf, passedOn, queryOf, readRows } from './history'
import { ATTACHED, codeOf, decodeOrder, encodeOrder, findProgram, OP, seqnoOf, tokenAccount, tokenBalance } from './message'
import type { State, TonServers } from './servers'
import { opOf, type Tx } from './transaction'
import { bytesToHex } from 'viem'

/** Far more than the wallet's own part of any transfer costs. */
const OWN_FEE = 10_000_000n
/** How long the network accepts a transfer, in seconds. The review is too old after half of that. */
const LIFETIME = 10 * 60
/** Two orders right after each other would have the same number, and only one of them could be carried out. */
const SOON = 60_000
/** Stands for any owner, to learn how a token makes its accounts without telling the server whose they are. */
const SOMEBODY = `0:${'34'.repeat(32)}`
/** The clocks of this device and of the network may differ this much, in seconds. */
const HOUR = 3600

export function openTon(net: TonNet, network: Network, servers: TonServers): Chain {
  const boxOf = (owner: string, token: Token) => tokenAccount(owner, accountOf(token.address), token.program ?? '')
  /** The newest transactions, back to the moment `since`. */
  async function transactions(account: string, limit: number, since = Infinity): Promise<Tx[]> {
    const all = await servers.ask((s) => s.transactions(account, { limit }))
    for (let page = 0, more = all.length; more >= limit && all.at(-1)!.time > since; page++) {
      if (page > 20) throw new Error('This account has too many transactions for a free server')
      const next = await servers.ask((s) => s.transactions(account, { limit, before: all.at(-1)! }))
      all.push(...next)
      more = next.length
    }
    return all
  }

  /**
   * The state of the sender, from the server that names the lowest number for the next order. With a number that is too high, a
   * dishonest server could keep a transfer that seems refused, and pass it on after the user has sent it again.
   */
  async function sender(owner: string): Promise<State> {
    const answers = await servers.every((s) => s.state(owner))
    const states = answers.filter((a) => !(a instanceof Error)) as State[]
    const seqno = (s: State) => (s.data ? seqnoOf(s.data) : 0)
    return states.length ? states.reduce((a, b) => (seqno(b) < seqno(a) ? b : a)) : servers.ask((s) => s.state(owner))
  }

  async function prepare({ from, to, holding, native, amount, memo, pending = [] }: TransferRequest): Promise<Prepared> {
    const [owner, target] = [accountOf(from), accountOf(to)]
    const token = holding.asset === 'native' ? null : holding
    if (token && target === accountOf(token.asset)) throw new TransferError('token-contract')
    if (amount !== 'all' && amount <= 0n) throw new TransferError('amount')
    if (holding.balance <= 0n) throw new TransferError(token ? 'amount' : 'gas')
    if (amount !== 'all' && amount > holding.balance) throw new TransferError('balance')
    if (pending.length) throw new TransferError('busy')

    const [mine, there, needsMemo] = await Promise.all([sender(owner), servers.ask((s) => s.state(target)), memo ? false : servers.wantsMemo(target)])
    const time = mine.time ?? there.time ?? await servers.ask((s) => s.time())
    if (Math.abs(time - Date.now() / 1000) > HOUR) throw new Error('The time makes no sense')
    // The account of a token is no wallet. Coins sent there are lost.
    if (there.code && [...network.tokens, holding].some((t) => t.program && codeOf(t.program) === bytesToHex(there.code!.hash).slice(2))) throw new TransferError('contract')
    const cost = OWN_FEE + (token ? ATTACHED : 0n)
    const value = amount !== 'all' ? amount : token ? holding.balance : mine.balance - cost
    if (value <= 0n || mine.balance < cost + (token ? 0n : value)) throw new TransferError('gas')

    const transfer = { to, asset: holding.asset, amount: value, ...(memo ? { memo } : {}) }
    // Coins for an address without a contract must stay there, or a new wallet could never receive any.
    const order = { transfer, bounce: !!token || (there.active && formatAddress(net, target, true) === to), seqno: mine.data ? seqnoOf(mine.data) : 0, until: time + LIFETIME, ...(token ? { program: token.program ?? '' } : {}) }
    const unsigned = encodeOrder(net, owner, order)
    const read = decodeOrder(net, owner, unsigned)
    if (read.transfer.to !== to || read.transfer.asset !== holding.asset || read.transfer.amount !== value || read.transfer.memo !== (memo || undefined) || read.until !== order.until) throw new Error('The transaction does not match the request')
    const notes: Note[] = [...(needsMemo ? ['memo' as const] : []), ...(token ? ['refund' as const] : [])]
    return { unsigned, transfer: read.transfer, maxFee: cost, expires: order.until * 1000, stale: Date.now() + (LIFETIME / 2) * 1000, notes }
  }

  return {
    async holdings(from, custom) {
      const owner = accountOf(from)
      const tokens = [...network.tokens, ...custom]
      const [mine, ...boxes] = await Promise.all([owner, ...tokens.map((t) => boxOf(owner, t))].map((account) => servers.ask((s) => s.state(account))))
      return [
        { network, asset: 'native', symbol: network.native.symbol, name: network.native.name, decimals: network.native.decimals, balance: mine!.balance, price: null },
        ...tokens.map((t, i): Holding => {
          const { data } = boxes[i]!
          const balance = data ? tokenBalance(data, t.program ?? '', owner, accountOf(t.address)) : 0n
          if (balance === null) throw new Error(`${t.symbol} could not be read`)
          return { network, asset: t.address, symbol: t.symbol, name: t.name, decimals: t.decimals, balance, price: null, custom: t.custom, program: t.program }
        }),
      ]
    },
    async lookup(contract) {
      const master = accountOf(contract)
      const known = network.tokens.find((t) => accountOf(t.address) === master)
      if (known) return { token: known, problem: 'known' }
      const found = await servers.ask((s) => s.jetton(master, SOMEBODY))
      if (!found) return null
      const program = found.account ? findProgram(master, found.code, SOMEBODY, found.account) : undefined
      const token = describeToken(network, formatAddress(net, master, true), found.symbol, found.name, found.decimals, program)
      return token && !program ? { ...token, problem: 'unsupported' } : token
    },
    prepare,
    async broadcast(signed) {
      const bag = signed.split(':')[0]!
      const verdicts = (await servers.every((s) => s.send(bag))).map((e) => {
        if (!(e instanceof Error) || (e instanceof HttpError && /duplicate message/i.test(e.body))) return null
        const reason = e instanceof HttpError && [406, 500].includes(e.status) ? /cannot apply external message.*/i.exec(e.body)?.[0].replace(/["}].*$/, '') : undefined
        return reason ? new Refused(reason.slice(0, 160)) : e
      })
      // Every server tries the message on its own copy of the network, and some copies fall behind.
      if (verdicts.some((v) => v === null)) return
      throw verdicts.find((v) => !(v instanceof Refused)) ?? verdicts[0]!
    },
    async outcome({ hash, time, expires, owner: from }): Promise<Outcome> {
      const owner = accountOf(from ?? '')
      // Ask for the time first: whatever happened until then must be part of the second answer.
      const late = expires && Date.now() > expires + SOON ? (await servers.ask((s) => s.time())) * 1000 > expires + SOON : false
      const own = await transactions(owner, 20, time - LIFETIME * 1000)
      const t = own.find((t) => orderOf(t) === hash)
      if (!t) return late ? { status: 'failed', fee: 0n } : { status: 'pending' }
      const [sent] = t.out
      // The order was accepted, but the wallet could not pay for it.
      if (!sent?.to) return { status: 'failed', fee: t.fee }
      const cost = t.fee + sent.fee
      if (opOf(sent) !== OP.transfer) return { status: 'success', fee: cost }

      const passed = passedOn(sent, await transactions(sent.to, 20, time - LIFETIME * 1000))
      if (passed === null) return { status: 'pending' }
      // The rest of the attached TON comes back a moment later.
      const back = own.find(({ in: m, lt }) => m && lt > t.lt && (passed ? opOf(m) === OP.rest && queryOf(m.body) === queryOf(sent.body) : m.bounced && m.from === sent.to))
      if (!back && Date.now() < t.time + SOON) return { status: 'pending' }
      return { status: passed ? 'success' : 'failed', fee: cost + sent.value + (back?.fee ?? 0n) - (back?.in?.value ?? 0n) }
    },
    async history(from, custom): Promise<HistoryPage> {
      const owner = accountOf(from)
      try {
        const tokens = [...network.tokens, ...custom]
        const accounts = tokens.map((t) => boxOf(owner, t))
        const [own, ...lists] = await Promise.all([owner, ...accounts].map((account) => transactions(account, 50)))
        return readRows(net, network, own!, new Map(tokens.map((token, i) => [accounts[i]!, { token, txs: lists[i]! }])))
      } catch { return { items: [], hidden: 0, problem: 'offline' } }
    },
  }
}
