// One network of Bitcoin's kind, through the interface of block explorers like mempool.space (Esplora).
import { WrongNetwork } from '../endpoint'
import type { Network } from '../networks'
import { HttpError, type Server, Servers, serversFor } from '../servers'
import { type Chain, type HistoryItem, type Prepared, Refused, type Speed, TransferError, type TransferRequest } from '../types'
import { type Branch, type Coin, scriptAt, scriptOf } from './coin'
import { idOf, parse, readPlan, writePlan } from './plan'
import { dustOf, select, SMALLEST } from './select'
import { one, sync, Wallet } from './wallet'

const LIFETIME = 10 * 60_000
/** Nodes forget a transaction that waits this long. Before that, one that no server knows may still arrive. */
const PATIENCE = 14 * 24 * 3_600_000
/** For each speed: the number of blocks to aim for, and a floor in thousandths of a satoshi for each virtual byte. */
const SPEEDS: Record<Speed, [blocks: string, floor: number]> = { slow: ['144', 200], normal: ['6', 500], fast: ['2', 1000] }
/** Above any fee that was ever needed. A server that asks for more is broken or dishonest. */
const MAX_RATE = 3_000_000

export const bitcoinServers = (network: Network, urls: string[]) => serversFor(`${network.id} ${network.genesis}`, urls, () => new Servers(urls, async (_, server) => {
  if ((await server.text('/block-height/0')).trim() !== network.genesis) throw new WrongNetwork(`Not ${network.name}`)
}))

let wallets = new WeakMap<Servers, Map<string, Wallet>>()
/** Forgets every account. Used when the wallet is locked. */
export function forgetWallets() { wallets = new WeakMap() }

export function openBitcoin(coin: Coin, network: Network, servers: Servers, flip: () => boolean = () => crypto.getRandomValues(new Uint8Array(1))[0]! < 128): Chain {
  const walletOf = (owner: string) => {
    const known = wallets.get(servers) ?? new Map<string, Wallet>()
    wallets.set(servers, known)
    const wallet = known.get(owner) ?? new Wallet()
    known.set(owner, wallet)
    return wallet
  }
  const raws = new Map<string, string>()
  /** A whole earlier transaction. Its hash proves that the server did not change it. */
  const earlier = async (txid: string) => {
    let raw = raws.get(txid)
    if (!raw) {
      raw = (await servers.talk(async (server) => { const text = (await server.text(`/tx/${txid}/hex`)).trim(); if (idOf(parse(text)) !== txid) throw new Error('The server changed a transaction'); return text }))
      raws.set(txid, raw)
    }
    return raw
  }
  const rateFor = (speed: Speed) => servers.talk(async (server) => {
    const [blocks, floor] = SPEEDS[speed]
    const estimates = JSON.parse(await server.text('/fee-estimates')) as Record<string, unknown>
    // The estimate for the nearest number of blocks that is not larger.
    const key = Object.keys(estimates).map(Number).filter((n) => n <= Number(blocks)).sort((a, b) => b - a)[0] ?? Object.keys(estimates).map(Number).sort((a, b) => a - b)[0]
    const rate = Math.ceil(Number(estimates[String(key)]) * 1000)
    if (!Number.isFinite(rate) || rate <= 0 || rate > MAX_RATE) throw new Error('The fee could not be read')
    return Math.max(rate, floor)
  })

  async function prepare({ from, to, holding, amount, speed = 'normal', pending = [] }: TransferRequest): Promise<Prepared> {
    if (amount !== 'all' && amount <= 0n) throw new TransferError('amount')
    if (amount !== 'all' && amount > holding.balance) throw new TransferError('balance')
    const wallet = walletOf(from)
    const [, rate, height] = await Promise.all([sync(servers, coin, from, wallet, 5000), rateFor(speed), servers.talk(async (s) => Number(await s.text('/blocks/tip/height')))])
    // A server may not know yet what this wallet sent a moment ago, and then its coins would look free.
    await Promise.all(pending.filter((id) => !wallet.txs.has(id)).map(async (id) => { for (const t of await servers.every((s) => one(s, id))) if (t && !(t instanceof Error)) wallet.txs.set(id, t) }))
    if (!Number.isSafeInteger(height) || height < 0 || height >= 500_000_000) throw new Error('The height makes no sense')
    const script = scriptOf(coin, to)
    const least = dustOf(script)
    if (amount !== 'all' && amount < least) throw new TransferError('min-send', undefined, least)

    const all = wallet.coins()
    const settled = all.filter((c) => c.settled)
    const waiting = all.filter((c) => !c.settled).reduce((n, c) => n + c.value, 0n)
    const choice = select(settled, amount, script, BigInt(rate))
    if (!choice) throw new TransferError(waiting > 0n ? 'waiting' : 'gas')
    if (choice.amount < least) throw new TransferError('min-send', undefined, least)

    const chosen = choice.inputs.toSorted((a, b) => (a.txid < b.txid ? -1 : a.txid > b.txid ? 1 : a.vout - b.vout))
    const waitingIds = [...new Set(chosen.map((c) => c.txid))]
    // Free servers limit how much can be asked at once.
    await Promise.all(Array.from({ length: 4 }, async () => { for (let id = waitingIds.pop(); id; id = waitingIds.pop()) await earlier(id) }))
    const inputs = await Promise.all(chosen.map(async (c) => ({ txid: c.txid, vout: c.vout, path: [c.spot.branch, c.spot.index] as [Branch, number], from: await earlier(c.txid) })))
    const index = wallet.next[1]
    const outputs = [{ script, value: choice.amount }, ...(choice.change ? [{ script: scriptAt(from, 1, index), value: choice.change }] : [])]
    // The order of the outputs must not tell which one is the change.
    const swap = outputs.length > 1 && flip()
    if (swap) outputs.reverse()
    const unsigned = writePlan({ inputs, outputs, change: choice.change ? [swap ? 0 : 1, index] : null, height })
    const read = readPlan(coin, from, unsigned)
    if (read.to !== to || read.amount !== choice.amount || read.fee !== choice.fee || (amount !== 'all' && read.amount !== amount)) throw new Error('The transaction does not match the request')
    return { unsigned, transfer: { to, asset: 'native', amount: read.amount }, maxFee: read.fee, stale: Date.now() + LIFETIME, notes: amount === 'all' && waiting > 0n ? ['waiting'] : [] }
  }

  return {
    async holdings(owner) {
      const wallet = walletOf(owner)
      await sync(servers, coin, owner, wallet, 1000)
      const { native } = network
      return [{ network, asset: 'native', symbol: native.symbol, name: native.name, decimals: native.decimals, balance: wallet.coins().reduce((n, c) => n + c.value, 0n), price: null }]
    },
    next: (owner) => { const w = walletOf(owner); return w.time ? w.next[0] : undefined },
    lookup: async () => null,
    prepare,
    async broadcast(signed) {
      const answers = await servers.every((server) => server.text('/tx', signed))
      const verdicts = answers.map((a) => {
        if (typeof a === 'string') return null
        const reason = a instanceof HttpError && a.status === 400 ? /-2[2567]\b.*/.exec(a.body)?.[0] : undefined
        return reason ? (/already|known/i.test(reason) ? null : new Refused(reason.slice(0, 160))) : a
      })
      // Servers can fall behind, so one that took it settles the matter.
      if (verdicts.some((v) => v === null)) return
      throw verdicts.find((v) => !(v instanceof Refused)) ?? verdicts[0]!
    },
    async outcome({ hash, time }) {
      const answers = await servers.every(async (server: Server) => JSON.parse(await server.text(`/tx/${hash}`)) as { txid?: string; fee?: number; status?: { confirmed?: boolean } })
      const found = answers.filter((a) => !(a instanceof Error) && a.txid === hash) as { fee: number; status?: { confirmed?: boolean } }[]
      const settled = found.find((t) => t.status?.confirmed)
      if (settled) return { status: 'success', fee: BigInt(settled.fee) }
      const unknown = answers.every((a) => a instanceof HttpError && a.status === 404)
      return unknown && Date.now() > time + PATIENCE ? { status: 'failed', fee: 0n } : { status: 'pending' }
    },
    async history(owner) {
      const wallet = walletOf(owner)
      try { await sync(servers, coin, owner, wallet, 30_000) } catch { return { items: [], hidden: 0, problem: 'offline' } }
      let hidden = 0
      const items: HistoryItem[] = []
      for (const t of wallet.newest()) {
        const mine = (list: { address: string; value: bigint }[]) => list.filter((p) => wallet.spots.has(p.address))
        const others = t.outputs.filter((o) => !wallet.spots.has(o.address) && o.address)
        const [paid, got] = [mine(t.inputs).length > 0, mine(t.outputs).reduce((n, o) => n + o.value, 0n)]
        if (!paid && got < SMALLEST) { hidden++; continue }
        const direction = !paid ? 'in' : others.length ? 'out' : 'self'
        const amount = direction === 'out' ? others.reduce((n, o) => n + o.value, 0n) : got
        const other = direction === 'out' ? others[0]!.address : direction === 'in' ? t.inputs.find((i) => i.address)?.address : undefined
        items.push({
          hash: t.id, networkId: network.id, direction, other: other ?? mine(t.outputs)[0]?.address ?? '', asset: 'native', symbol: network.native.symbol, decimals: network.native.decimals, amount: amount.toString(),
          time: t.time || Date.now(), status: t.confirmed ? 'success' : 'pending', ...(paid ? { fee: t.fee.toString() } : {}),
        })
      }
      return { items: items.slice(0, 200), hidden }
    },
  }
}
