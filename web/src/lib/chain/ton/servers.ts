// The free servers of TON. They speak two languages, and each allows only about one question per second, so the questions wait in line.
import { base64 } from '@scure/base'
import { WrongNetwork } from '../endpoint'
import type { Network } from '../networks'
import { askText, HttpError, type Json, whole } from '../servers'
import { type Cell, cell, fromBag, hexBag, Reader, toBag } from './cell'
import { readTransaction, type Tx } from './transaction'

/** `time` is the time of the newest block, if the server sends it along. */
export type State = { active: boolean; balance: bigint; code: Cell | null; data: Cell | null; time?: number }
export type Jetton = { name: string; symbol: string; decimals: number; code: Cell; account: string | null }
type Page = { limit: number; before?: Tx }
export interface TonServer {
  check(network: Network): Promise<void>
  state(account: string): Promise<State>
  transactions(account: string, page: Page): Promise<Tx[]>
  /** Seconds since 1970, from the newest block. */
  time(): Promise<number>
  send(bag: string): Promise<void>
  /** What a token says about itself, and which account it gives to `owner`. Null when it is not a token. */
  jetton(master: string, owner: string): Promise<Jetton | null>
  /** Whether the owner of an account asks for a memo, as exchanges do. */
  wantsMemo?(account: string): Promise<boolean>
}

type Line = (path: string, body?: unknown) => Promise<Json>
const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const list = (value: unknown): Json[] => { if (!Array.isArray(value)) throw new Error('Expected a list'); return value as Json[] }
const some = (text: unknown, read: (text: string) => Cell) => (typeof text === 'string' && text ? read(text) : null)
const base = (text: string) => fromBag(base64.decode(text))
const slice = (account: string) => cell().address(account).end()
const account = (c: Cell) => { try { return new Reader(c).address() } catch { return null } }

/** The interface of toncenter.com, which many nodes offer. */
const toncenter = (ask: Line): TonServer => {
  const result = async (path: string, body?: unknown) => { const { ok, result, error } = await ask(path, body); if (ok !== true) throw new Error(String(error).slice(0, 160)); return result }
  const get = async (account: string) => object(await result(`/getAddressInformation?address=${account}`))
  const run = async (address: string, method: string, stack: unknown[]) => { const r = object(await result('/runGetMethod', { address, method, stack })); return Number(r.exit_code) === 0 ? (r.stack as [string, Json][]) : null }
  return {
    async check(network) { if (object(object(await result('/getMasterchainInfo')).init).root_hash !== network.genesis) throw new WrongNetwork(`Not ${network.name}`) },
    async state(account) {
      const a = await get(account)
      if (!['active', 'uninitialized'].includes(String(a.state))) throw new Error(`The account is ${String(a.state)}`)
      return { active: a.state === 'active', balance: whole(a.balance), code: some(a.code, base), data: some(a.data, base), time: Number(whole(a.sync_utime)) }
    },
    async transactions(account, { limit, before }) {
      const from = before ? `&lt=${before.lt}&hash=${before.hash}` : ''
      const rows = list(await result(`/getTransactions?address=${account}&limit=${limit + (before ? 1 : 0)}&archival=true${from}`))
      return rows.map((t) => readTransaction(base(String(t.data)))).filter((t) => t.hash !== before?.hash)
    },
    time: async () => Number(whole((await get(`0:${'0'.repeat(64)}`)).sync_utime)),
    async send(boc) { await result('/sendBoc', { boc }) },
    async jetton(master, owner) {
      let data: Json
      try { data = object(await result(`/getTokenData?address=${master}`)) } catch (e) { if (e instanceof HttpError && [404, 409, 500, 503].includes(e.status)) return null; throw e }
      if (data.contract_type !== 'jetton_master') return null
      const about = object(data.jetton_content)
      const { name, symbol, decimals } = object(about.data)
      if (about.type !== 'onchain' || !symbol) throw new Error('This server does not know the name of the token')
      const at = await run(master, 'get_wallet_address', [['tvm.Slice', base64.encode(toBag(slice(owner)))]])
      const found = at && some(object(at[0]?.[1]).bytes, base)
      return { name: String(name ?? ''), symbol: String(symbol ?? ''), decimals: Number(decimals ?? 9), code: base(String(data.jetton_wallet_code)), account: found && account(found) }
    },
  }
}

/** The interface of tonapi.io. */
const tonapi = (ask: Line): TonServer => {
  const call = async (account: string, method: string, args = '') => { const r = await ask(`/v2/blockchain/accounts/${account}/methods/${method}${args}`); return r.success === true && Number(r.exit_code) === 0 ? list(r.stack) : null }
  const missing = <T>(e: unknown, otherwise: T) => { if (e instanceof HttpError && e.status === 404) return otherwise; throw e }
  const head = () => ask('/v2/blockchain/masterchain-head')
  return {
    async check(network) { if ((Number((await head()).global_id) >>> 0) !== network.chainId) throw new WrongNetwork(`Not ${network.name}`) },
    async state(account) {
      const a = await ask(`/v2/blockchain/accounts/${account}`).catch((e) => missing<Json>(e, { status: 'nonexist' }))
      if (!['active', 'uninit', 'nonexist'].includes(String(a.status))) throw new Error(`The account is ${String(a.status)}`)
      return { active: a.status === 'active', balance: whole(a.balance), code: some(a.code, hexBag), data: some(a.data, hexBag) }
    },
    async transactions(account, { limit, before }) {
      return list((await ask(`/v2/blockchain/accounts/${account}/transactions?limit=${limit}${before ? `&before_lt=${before.lt}` : ''}`)).transactions).map((t) => readTransaction(hexBag(String(t.raw))))
    },
    time: async () => Number(whole((await head()).gen_utime)),
    async send(boc) { await ask('/v2/blockchain/message', { boc }) },
    async jetton(master, owner) {
      const about = await ask(`/v2/jettons/${master}`).catch((e) => missing(e, null))
      if (!about) return null
      const [data, at] = [await call(master, 'get_jetton_data'), await call(master, 'get_wallet_address', `?args=${owner}`)]
      const { name, symbol, decimals } = object(about.metadata)
      const [code, found] = [some(data?.[4]?.cell, hexBag), some(at?.[0]?.cell, hexBag)]
      return code && { name: String(name ?? ''), symbol: String(symbol ?? ''), decimals: Number(decimals ?? 9), code, account: found && account(found) }
    },
    wantsMemo: async (account) => (await ask(`/v2/accounts/${account}`)).memo_required === true,
  }
}

/** `free` is the moment when the next question may be asked. */
type Connection = { server: TonServer; free: number; ready?: Promise<void> }
const pause = (ms: number) => new Promise((r) => setTimeout(r, ms))
/** Asks the server that is free first, and another one when it fails. */
export class TonServers {
  readonly #lines: Connection[]
  readonly #network: Network

  /** `gap` is the time between two questions to one server, in milliseconds. */
  constructor(network: Network, urls: string[], gap = 1100) {
    this.#network = network
    this.#lines = urls.map((given) => {
      const url = given.replace(/\/jsonRPC\/?$/, '')
      const ask: Line = async (path, body) => {
        const wait = line.free - Date.now()
        line.free = Math.max(Date.now(), line.free) + gap
        if (wait > 0) await pause(wait)
        // An empty answer to a message means that it was accepted.
        try { return object(JSON.parse((await askText(url, path, body === undefined ? {} : { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) })) || '{}')) } catch (e) {
          if (e instanceof HttpError && e.status === 429) line.free = Math.max(line.free, Date.now() + 3 * gap)
          throw e
        }
      }
      const line: Connection = { server: (/(^|\.)tonapi\.io$/.test(new URL(url).hostname) ? tonapi : toncenter)(ask), free: 0 }
      return line
    })
  }
  async #use<T>(line: Connection, use: (server: TonServer) => Promise<T>) {
    line.ready ??= line.server.check(this.#network)
    line.ready.catch(() => { line.ready = undefined })
    await line.ready
    return use(line.server)
  }
  async ask<T>(use: (server: TonServer) => Promise<T>): Promise<T> {
    let last: unknown = new Error('No server')
    // A limit passes soon, so every server gets a second chance.
    for (let round = 0; round < 2; round++) {
      const waiting = [...this.#lines].sort((a, b) => Math.max(a.free, Date.now()) - Math.max(b.free, Date.now()))
      for (const line of waiting) try { return await this.#use(line, use) } catch (e) { last = e }
      if (!(last instanceof HttpError && last.status === 429)) break
    }
    throw last
  }
  /** Does the same with every server, and gives what each one said. */
  every = <T>(use: (server: TonServer) => Promise<T>) => Promise.all(this.#lines.map((l) => this.#use(l, use).catch((e) => e as Error)))
  /** Whether this account needs a memo. Only some servers know, so no answer means nothing. */
  async wantsMemo(account: string): Promise<boolean> {
    for (const line of this.#lines) if (line.server.wantsMemo) try { return await this.#use(line, (s) => s.wantsMemo!(account)) } catch { /* asks the next one */ }
    return false
  }
  ready = () => this.ask(async () => {})
}
