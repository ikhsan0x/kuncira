// Dogecoin. Every account is one address, as in most wallets for this coin, because its free servers allow too few questions for more.
import type { Coin } from '../bitcoin/coin'
import { checkAmount, compose, itemsOf, settle } from '../bitcoin/compose'
import { idOf, parse, type Plan } from '../bitcoin/plan'
import { PATIENCE } from '../bitcoin/chain'
import type { Coins } from '../bitcoin/wallet'
import type { Tx } from '../bitcoin/explorer'
import { WrongNetwork } from '../endpoint'
import type { Network } from '../networks'
import { Servers, serversFor } from '../servers'
import type { Chain, Prepared, Speed, TransferRequest } from '../types'
import { nodeOf, readerOf } from './sources'

/** New coins rest for this many blocks. */
const NEW = 240
const spot = { branch: 0, index: 0 } as const

export type Sources = { readers: Servers; nodes: Servers }
/** A custom server is used for everything. */
export function dogecoinServers(network: Network, url?: string): Sources {
  const id = `${network.id} ${network.genesis}`
  const nodes = url ? [url] : network.rpc
  const readers = url ? [url] : network.history!
  return {
    nodes: serversFor(`${id} nodes`, nodes, () => new Servers(nodes, async (_, server) => { if (await nodeOf(server).genesis() !== network.genesis) throw new WrongNetwork(`Not ${network.name}`) })),
    // Their addresses name the network, or belong to a node that was checked.
    readers: serversFor(`${id} readers`, readers, () => new Servers(readers, async () => {})),
  }
}

export function openDogecoin(coin: Coin, network: Network, { readers, nodes }: Sources, flip: () => boolean = () => crypto.getRandomValues(new Uint8Array(1))[0]! < 128): Chain {
  const code = network.testnet ? 'DOGETEST' : 'DOGE'
  const raws = new Map<string, string>()
  /** A whole earlier transaction. Its hash proves that the server did not change it. */
  const earlier = async (txid: string) => {
    const raw = raws.get(txid) ?? await nodes.talk(async (server) => { const text = await nodeOf(server).raw(txid); if (text === null) throw new Error('The server does not know a transaction'); if (idOf(parse(text)) !== txid) throw new Error('The server changed a transaction'); return text })
    raws.set(txid, raw)
    return raw
  }
  /** Without an answer, the least fee counts, which Dogecoin Core recommends anyway. */
  const rateFor = async (speed: Speed) => {
    const [blocks, floor] = coin.speeds[speed]
    const rate = await nodes.talk(async (server) => { const rate = await nodeOf(server).rate(blocks); if (!Number.isFinite(rate) || rate > coin.most) throw new Error('The fee could not be read'); return rate }).catch(() => 0)
    return Math.max(Math.ceil(rate), floor)
  }

  async function prepare({ from, to, holding, amount, speed = 'normal', pending = [] }: TransferRequest): Promise<Prepared> {
    checkAmount(amount, holding.balance)
    const [rate, found] = await Promise.all([rateFor(speed), readers.talk((server) => readerOf(server, code).coins(from))])
    const mine = new Map(found.map((c) => [`${c.txid}:${c.vout}`, c]))
    // A reader may not know yet what this wallet sent a moment ago, and then its coins would look free.
    const sent = new Map<string, Tx>()
    await Promise.all(pending.map(async (id) => { for (const t of await readers.every((server) => readerOf(server, code).one(id))) if (t && !(t instanceof Error)) sent.set(id, t) }))
    for (const t of sent.values()) t.outputs.forEach((o, vout) => { if (o.address === from && !mine.has(`${t.id}:${vout}`)) mine.set(`${t.id}:${vout}`, { txid: t.id, vout, value: o.value, height: t.confirmed ? t.height : null }) })
    for (const t of sent.values()) for (const i of t.inputs) mine.delete(`${i.txid}:${i.vout}`)
    // Coins from others are settled once they are in a block.
    const own = async (id: string) => { const t = sent.get(id) ?? await readers.talk((server) => readerOf(server, code).one(id)); return !!t && t.inputs.every((i) => i.address === from) }
    const coins: (Coins & { height: number | null })[] = await Promise.all([...mine.values()].map(async (c) => ({ ...c, spot, settled: c.height !== null || await own(c.txid) })))

    for (;;) {
      const prepared = await compose({ coin, from, to, amount, rate, coins, back: 0, earlier, flip })
      // New coins of a miner look like all others, until the transaction that made them is here.
      const made = (JSON.parse(prepared.unsigned) as Plan).inputs.map((i) => parse(i.from)).filter((t) => t.inputs[0]!.index === 0xffffffff).map(idOf)
      const young = coins.filter((c) => c.settled && made.includes(c.txid))
      if (!young.length) return prepared
      const height = await nodes.talk((server) => nodeOf(server).height())
      const resting = young.filter((c) => height - c.height! + 1 < NEW)
      if (!resting.length) return prepared
      for (const c of resting) c.settled = false
    }
  }

  return {
    async holdings(owner) {
      const { native } = network
      return [{ network, asset: 'native', symbol: native.symbol, name: native.name, decimals: native.decimals, balance: await readers.talk((server) => readerOf(server, code).balance(owner)), price: null }]
    },
    lookup: async () => null,
    prepare,
    broadcast: async (signed) => settle(await nodes.every(async (server) => { await nodeOf(server).send(signed); return null })),
    async outcome({ hash, time }) {
      const found = await readers.talk((server) => readerOf(server, code).one(hash))
      if (found?.confirmed) return { status: 'success', fee: found.fee }
      if (found || Date.now() < time + PATIENCE) return { status: 'pending' }
      const answers = await Promise.all([readers.every((server) => readerOf(server, code).one(hash)), nodes.every((server) => nodeOf(server).raw(hash))])
      return answers.flat().every((a) => a === null) ? { status: 'failed', fee: 0n } : { status: 'pending' }
    },
    async history(owner, _, stored = () => false) {
      try {
        const found = await readers.talk((server) => readerOf(server, code).recent(owner, stored))
        return itemsOf(coin, network, found, (address) => address === owner)
      } catch { return { items: [], hidden: 0, problem: 'offline' } }
    },
  }
}
