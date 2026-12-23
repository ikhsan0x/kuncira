// One network of Bitcoin's kind, through the interface of block explorers.
import { WrongNetwork } from '../endpoint'
import type { Network } from '../networks'
import { Servers, serversFor } from '../servers'
import type { Chain, Prepared, Speed, TransferRequest } from '../types'
import type { Coin } from './coin'
import { checkAmount, compose, itemsOf, settle } from './compose'
import { explorerOf } from './explorer'
import { idOf, parse, withoutMweb } from './plan'
import { sync, Wallet } from './wallet'

/** Nodes forget a transaction that waits this long. Before that, one that no server knows may still arrive. */
export const PATIENCE = 14 * 24 * 3_600_000

export const bitcoinServers = (network: Network, urls: string[]) => serversFor(`${network.id} ${network.genesis}`, urls, () => new Servers(urls, async (_, server) => {
  if (await explorerOf(server).genesis() !== network.genesis) throw new WrongNetwork(`Not ${network.name}`)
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
      raw = await servers.talk(async (server) => { const text = withoutMweb(await explorerOf(server).raw(txid)); if (idOf(parse(text)) !== txid) throw new Error('The server changed a transaction'); return text })
      raws.set(txid, raw)
    }
    return raw
  }
  const rateFor = (speed: Speed) => servers.talk(async (server) => {
    const [blocks, floor] = coin.speeds[speed]
    const rate = Math.ceil(await explorerOf(server).rate(blocks))
    if (!Number.isFinite(rate) || rate <= 0 || rate > coin.most) throw new Error('The fee could not be read')
    return Math.max(rate, floor)
  })

  async function prepare({ from, to, holding, amount, speed = 'normal', pending = [] }: TransferRequest): Promise<Prepared> {
    checkAmount(amount, holding.balance)
    const wallet = walletOf(from)
    const [rate] = await Promise.all([rateFor(speed), sync(servers, coin, from, wallet, 5000)])
    // A server may not know yet what this wallet sent a moment ago, and then its coins would look free.
    await Promise.all(pending.filter((id) => !wallet.txs.has(id)).map(async (id) => { for (const t of await servers.every((s) => explorerOf(s).one(id))) if (t && !(t instanceof Error)) wallet.txs.set(id, t) }))
    return compose({ coin, from, to, amount, rate, coins: wallet.coins(), back: wallet.next[1], earlier, flip })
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
    broadcast: async (signed) => settle(await servers.every(async (server) => { await explorerOf(server).send(signed); return null })),
    async outcome({ hash, time }) {
      const answers = await servers.every((server) => explorerOf(server).one(hash))
      const settled = answers.find((t) => t && !(t instanceof Error) && t.confirmed)
      if (settled && !(settled instanceof Error)) return { status: 'success', fee: settled.fee }
      return answers.every((t) => t === null) && Date.now() > time + PATIENCE ? { status: 'failed', fee: 0n } : { status: 'pending' }
    },
    async history(owner) {
      const wallet = walletOf(owner)
      try { await sync(servers, coin, owner, wallet, 30_000) } catch { return { items: [], hidden: 0, problem: 'offline' } }
      const { items, hidden } = itemsOf(coin, network, wallet.newest(), (address) => wallet.spots.has(address))
      return { items: items.slice(0, 200), hidden }
    },
  }
}
