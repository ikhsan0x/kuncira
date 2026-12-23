// Dogecoin's free servers. None of them does everything: readers show what an address has, and nodes know every transaction and pass new ones on.
import { explorerOf, type Party, type Tx } from '../bitcoin/explorer'
import { HttpError, type Json, type Server, whole } from '../servers'
import type { Address } from '../types'

export type Unspent = { txid: string; vout: number; value: bigint; height: number | null }
export type Reader = {
  /** What an address holds, with everything that waits for a block. */
  balance(address: Address): Promise<bigint>
  coins(address: Address): Promise<Unspent[]>
  /** One transaction, or null when the server does not know it. */
  one(id: string): Promise<Tx | null>
  /** The newest transactions, without those that are `stored`. */
  recent(address: Address, stored: (id: string) => boolean): Promise<Tx[]>
}
export type Node = {
  genesis(): Promise<string>
  height(): Promise<number>
  /** The bytes of a transaction in hexadecimal digits, or null when the server does not know it. */
  raw(id: string): Promise<string | null>
  /** In thousandths of the smallest unit for each byte. */
  rate(blocks: number): Promise<number>
  send(signed: string): Promise<void>
}

const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const array = (value: unknown): unknown[] => { if (!Array.isArray(value)) throw new Error('Expected a list'); return value }
const hash = (value: unknown): string => { if (!/^[0-9a-f]{64}$/.test(String(value))) throw new Error('The transaction makes no sense'); return String(value) }
const number = (value: unknown): number => { if (!Number.isSafeInteger(value) || (value as number) < 0) throw new Error('Expected a whole number'); return value as number }
/** An amount that must be there, because an empty answer would look like an empty account. */
const sum = (value: unknown): bigint => { if (value === undefined || value === null) throw new Error('Expected an amount'); return whole(value) }
/** An amount in whole coins, such as "-12.50000000". */
function units(value: unknown): bigint {
  const parts = /^(-?)(\d{1,12})\.(\d{8})$/.exec(String(value))
  if (!parts) throw new Error('Expected an amount')
  return BigInt(`${parts[2]}${parts[3]}`) * (parts[1] ? -1n : 1n)
}
/** Asks several questions at a time, but not all at once. */
async function inTurn<T, R>(list: T[], ask: (item: T) => Promise<R>): Promise<R[]> {
  const [made, waiting] = [new Array<R>(list.length), [...list.keys()]]
  await Promise.all(Array.from({ length: 4 }, async () => { for (let i = waiting.shift(); i !== undefined; i = waiting.shift()) made[i] = await ask(list[i]!) }))
  return made
}
const orNull = async <T>(ask: Promise<T>, ...codes: number[]): Promise<T | null> => { try { return await ask } catch (e) { if (e instanceof HttpError && codes.includes(e.status)) return null; throw e } }

/** SoChain takes 2,500 questions a day, and gives lists in pages of ten. */
const [PAGE, MOST_COINS, MOST_NEW] = [10, 20, 5]
function sochain(server: Server, code: string): Reader {
  const ask = async (what: string, rest: string) => object(object(JSON.parse(await server.text(`/${what}/${code}/${rest}`))).data)
  const read = (t: Json): Tx => {
    const [inputs, outputs] = [array(t.inputs).map(object), array(t.outputs).map(object).map((o, n): Party => { if (o.index !== n) throw new Error('The transaction makes no sense'); return { address: String(o.address ?? ''), value: units(o.value) } })]
    const confirmed = number(t.confirmations) > 0
    return {
      id: hash(t.hash), inputs: inputs.map((i) => ({ address: String(i.address ?? ''), value: units(i.value), txid: String(object(i.previous_output).hash ?? ''), vout: Number(object(i.previous_output).index ?? 0) })), outputs,
      fee: units(t.fee), confirmed, height: confirmed ? number(t.block_height) : 0, time: confirmed ? number(t.time) * 1000 : 0, delay: 1,
    }
  }
  const one = async (id: string) => { const t = await orNull(ask('transaction', id), 404); if (t && t.hash !== id) throw new Error('The server shows another transaction'); return t && read(t) }
  return {
    one,
    async balance(address) { const { confirmed, unconfirmed } = await ask('balance', address); return units(confirmed) + units(unconfirmed) },
    async coins(address) {
      const found = new Map<string, Unspent>()
      for (let page = 1; page <= MOST_COINS; page++) {
        const list = array((await ask('unspent_outputs', `${address}/${page}`)).outputs).map(object)
        for (const o of list) found.set(`${o.hash}:${o.index}`, { txid: hash(o.hash), vout: number(o.index), value: units(o.value), height: o.block === null ? null : number(o.block) })
        if (list.length < PAGE) break
      }
      return [...found.values()]
    },
    async recent(address, stored) {
      const fresh: string[] = []
      for (let page = 1; page <= MOST_NEW; page++) {
        const list = array((await ask('transactions', `${address}/${page}`)).transactions).map((t) => hash(object(t).hash))
        fresh.push(...list.filter((id) => !stored(id) && !fresh.includes(id)))
        if (list.length < PAGE || list.some(stored)) break
      }
      return (await inTurn(fresh, one)).filter((t) => t !== null)
    },
  }
}

/** BlockCypher does everything, but only for a hundred questions an hour. That is why it comes last. */
function blockcypher(server: Server): Reader & Node {
  const ask = async (path: string) => object(JSON.parse(await server.text(path)))
  const party = (o: Json, value: unknown): Party => ({ address: String((Array.isArray(o.addresses) && o.addresses[0]) || ''), value: value === undefined ? 0n : whole(value) })
  const read = (value: unknown): Tx => {
    const t = object(value)
    const confirmed = Number(t.confirmations) > 0
    return {
      id: hash(t.hash), inputs: array(t.inputs).map(object).map((i) => ({ ...party(i, i.output_value), txid: String(i.prev_hash ?? ''), vout: Number(i.output_index) })), outputs: array(t.outputs).map(object).map((o) => party(o, o.value)),
      fee: sum(t.fees), confirmed, height: confirmed ? number(t.block_height) : 0, time: confirmed ? Date.parse(String(t.confirmed)) : 0, delay: 1,
    }
  }
  return {
    genesis: async () => String((await ask('/blocks/0?limit=1')).hash),
    height: async () => number((await ask('')).height),
    balance: async (address) => sum((await ask(`/addrs/${address}/balance`)).final_balance),
    async coins(address) {
      const { txrefs = [], unconfirmed_txrefs: waiting = [] } = await ask(`/addrs/${address}?unspentOnly=true&limit=2000`)
      return [...array(txrefs), ...array(waiting)].map(object).map((o) => ({ txid: hash(o.tx_hash), vout: number(o.tx_output_n), value: sum(o.value), height: Number(o.confirmations) > 0 ? number(o.block_height) : null }))
    },
    async one(id) { const t = await orNull(ask(`/txs/${id}?limit=1000`), 404); return t && read(t) },
    recent: async (address, stored) => array((await ask(`/addrs/${address}/full?limit=25&txlimit=1000`)).txs ?? []).map(read).filter((t) => !stored(t.id)),
    async raw(id) { const t = await orNull(ask(`/txs/${id}?limit=1&includeHex=true`), 404); return t && String(t.hex) },
    async rate(blocks) { const t = await ask(''); return Number(blocks <= 2 ? t.high_fee_per_kb : blocks <= 5 ? t.medium_fee_per_kb : t.low_fee_per_kb) },
    async send(signed) {
      try { await server.text('/txs/push', JSON.stringify({ tx: signed })) } catch (e) {
        // It explains refusals in its own words.
        if (!(e instanceof HttpError) || ![400, 409].includes(e.status)) throw e
        if (!/already exists/i.test(e.body)) throw /validating|orphan|missing|double|spent/i.test(e.body) ? new HttpError(400, `-26: ${String(object(JSON.parse(e.body)).error)}`) : e
      }
    },
  }
}

/** Dogecoin Core itself, which knows no addresses. */
function core(server: Server): Node {
  const call = async (method: string, ...params: unknown[]) => {
    const { result, error } = object(JSON.parse(await server.text('', JSON.stringify({ jsonrpc: '1.0', id: 1, method, params }))))
    if (error) throw new HttpError(400, `${Number(object(error).code)}: ${String(object(error).message)}`)
    return result
  }
  return {
    genesis: async () => String(await call('getblockhash', 0)),
    height: async () => number(await call('getblockcount')),
    async raw(id) { try { return String(await call('getrawtransaction', id)) } catch (e) { if (e instanceof HttpError && e.body.startsWith('-5:')) return null; throw e } },
    // In whole coins for a thousand bytes, and below zero when it cannot tell yet.
    rate: async (blocks) => Math.round(Number(object(await call('estimatesmartfee', blocks)).feerate) * 1e8),
    async send(signed) { await call('sendrawtransaction', signed) },
  }
}

/** A server of the user's own, which has to do everything alone. */
function blockbook(server: Server): Reader & Node {
  const explorer = explorerOf(server)
  const ask = async (path: string) => JSON.parse(await server.text(path)) as unknown
  return {
    genesis: explorer.genesis, height: explorer.height, one: explorer.one, rate: explorer.rate, send: explorer.send,
    async raw(id) { return (await explorer.one(id)) && explorer.raw(id) },
    async balance(address) { const a = object(await ask(`/address/${address}?details=basic`)); return sum(a.balance) + BigInt(String(a.unconfirmedBalance ?? 0)) },
    coins: async (address) => array(await ask(`/utxo/${address}`)).map(object).map((o) => ({ txid: hash(o.txid), vout: Number(o.vout ?? 0), value: sum(o.value), height: Number(o.confirmations) > 0 ? number(o.height) : null })),
    recent: async (address, stored) => (await explorer.collect([address], (t) => stored(t.id))).filter((t) => !stored(t.id)),
  }
}

const kindOf = (server: Server) => { const { hostname } = new URL(server.url); return hostname === 'api.blockcypher.com' ? blockcypher(server) : /\/v2\/*$/.test(server.url) ? blockbook(server) : null }
/** `code` is what SoChain calls the network. */
export const readerOf = (server: Server, code: string): Reader => kindOf(server) ?? sochain(server, code)
export const nodeOf = (server: Server): Node => kindOf(server) ?? core(server)
