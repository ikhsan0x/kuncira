// What the wallet asks a block explorer. Servers speak one of two languages: Esplora, like mempool.space, or Blockbook.
import { HttpError, type Json, type Server, whole } from '../servers'
import type { Address } from '../types'

export type Party = { address: Address; value: bigint }
export type Tx = { id: string; inputs: (Party & { txid: string; vout: number })[]; outputs: Party[]; fee: bigint; confirmed: boolean; height: number; time: number
  /** How many blocks have to record it before its coins can be spent. */
  delay: number
}
export type Explorer = {
  /** The hash of the first block, which proves the network. */
  genesis(): Promise<string>
  /** The number of the newest block. */
  height(): Promise<number>
  /** One transaction, or null when the server does not know it. */
  one(id: string): Promise<Tx | null>
  /** The bytes of a transaction, in hexadecimal digits. */
  raw(id: string): Promise<string>
  /** The transactions of these addresses. It can stop at a page with something already `known`, because newer ones come first. */
  collect(addresses: Address[], known: (t: Tx) => boolean): Promise<Tx[]>
  /** Whether every address costs a question of its own. */
  single(): boolean
  /** The fee that gets a transaction into one of the next blocks, in thousandths of the smallest unit for each virtual byte. */
  rate(blocks: number): Promise<number>
  send(signed: string): Promise<void>
}

/** Servers give transactions in pages. An account beyond this is too large for free servers. */
const MOST_PAGES = 40
const PAGE = 25
const tooMany = () => new Error('This account has too many transactions for a free server')

const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const array = (value: unknown): unknown[] => { if (!Array.isArray(value)) throw new Error('Expected a list'); return value }
const checked = (t: Tx): Tx => { if (!/^[0-9a-f]{64}$/.test(t.id)) throw new Error('The transaction makes no sense'); return t }
/** New coins rest for 100 blocks. Payments out of Litecoin's private side rest for 6, and are made beside its own output, whose address begins with ltc1g. */
const delayOf = (made: boolean, outputs: Party[]) => (made ? 100 : outputs[0]?.address.startsWith('ltc1g') ? 6 : 1)
const number = (value: unknown) => { if (!Number.isSafeInteger(value)) throw new Error('Expected a whole number'); return value as number }
const same = (t: Tx, id: string): Tx => { if (t.id !== id) throw new Error('The server shows another transaction'); return t }
/** Reads several addresses at a time, but not all at once, because free servers limit that. */
async function inTurn(addresses: Address[], lanes: number, read: (address: Address) => Promise<void>) {
  const waiting = [...addresses]
  await Promise.all(Array.from({ length: lanes }, async () => { for (let a = waiting.shift(); a; a = waiting.shift()) await read(a) }))
}

/** Servers that cannot answer for many addresses at once, and those that give their fees in another way. */
const [without, simple] = [new Set<string>(), new Set<string>()]
function esplora(server: Server): Explorer {
  const read = (value: unknown): Tx => {
    const t = object(value)
    const status = object(t.status)
    const party = (value: unknown): Party => { const o = object(value); return { address: String(o.scriptpubkey_address ?? ''), value: whole(o.value) } }
    if (typeof status.confirmed !== 'boolean') throw new Error('The transaction makes no sense')
    const [inputs, outputs] = [array(t.vin).map(object), array(t.vout).map(party)]
    return checked({
      id: String(t.txid), inputs: inputs.map((i) => ({ ...party(i.prevout), txid: String(i.txid), vout: Number(i.vout) })), outputs,
      fee: whole(t.fee), confirmed: status.confirmed, height: Number(status.block_height ?? 0), time: Number(status.block_time ?? 0) * 1000, delay: delayOf(inputs.some((i) => i.is_coinbase), outputs),
    })
  }
  const page = async (path: string, body?: string) => array(JSON.parse(await server.text(path, body))).map(read)
  const missing = (e: unknown, ...codes: number[]) => { if (!(e instanceof HttpError && codes.includes(e.status))) throw e }
  return {
    genesis: async () => (await server.text('/block-height/0')).trim(),
    height: async () => number(Number(await server.text('/blocks/tip/height'))),
    async one(id) { try { return same(read(JSON.parse(await server.text(`/tx/${id}`))), id) } catch (e) { missing(e, 404); return null } },
    raw: async (id) => (await server.text(`/tx/${id}/hex`)).trim(),
    single: () => without.has(server.url),
    async collect(addresses, known) {
      if (!addresses.length) return []
      if (!without.has(server.url)) try {
        const found: Tx[] = []
        for (let pages = 0; pages < MOST_PAGES; pages++) {
          const last = found.at(-1)?.id
          const more = await page(`/addresses/txs${last ? `?after_txid=${last}` : ''}`, JSON.stringify(addresses))
          if (more.some((t) => found.some((f) => f.id === t.id))) throw new Error('The server repeats a page')
          found.push(...more)
          if (!more.length || more.some(known)) return found
        }
        throw tooMany()
      } catch (e) { missing(e, 404, 405); without.add(server.url) }

      const found = new Map<string, Tx>()
      await inTurn(addresses, 4, async (address) => {
        let list = await page(`/address/${address}/txs`)
        for (let pages = 0; ; pages++) {
          for (const t of list) found.set(t.id, t)
          const settled = list.filter((t) => t.confirmed)
          if (settled.length < PAGE || list.some(known)) break
          if (pages > MOST_PAGES) throw tooMany()
          list = await page(`/address/${address}/txs/chain/${settled.at(-1)!.id}`)
        }
      })
      return [...found.values()]
    },
    async rate(blocks) {
      if (!simple.has(server.url)) try {
        const estimates = object(JSON.parse(await server.text('/fee-estimates')))
        // The estimate for the nearest number of blocks that is not larger.
        const known = Object.keys(estimates).map(Number).sort((a, b) => a - b)
        return Number(estimates[String(known.findLast((n) => n <= blocks) ?? known[0])]) * 1000
      } catch (e) { missing(e, 404); simple.add(server.url) }
      const fees = object(JSON.parse(await server.text('/v1/fees/recommended')))
      return Number(blocks <= 2 ? fees.fastestFee : blocks <= 6 ? fees.hourFee : fees.economyFee) * 1000
    },
    async send(signed) { await server.text('/tx', signed) },
  }
}

const pause = (ms: number) => new Promise((done) => { setTimeout(done, ms) })
/** Blockbook servers often allow only a few questions per second. They say so, and then the wallet waits. */
const PATIENT = 20
function blockbook(server: Server): Explorer {
  const text = async (path: string, body?: string): Promise<string> => {
    for (let tries = 1; ; tries++) try { return await server.text(path, body) } catch (e) { if (!(e instanceof HttpError && e.status === 429) || tries > PATIENT) throw e; await pause(1100) }
  }
  const read = (value: unknown): Tx => {
    const t = object(value)
    // Outputs without an address have a description in its place.
    const party = (o: Json): Party => { const a = Array.isArray(o.addresses) ? String(o.addresses[0]) : ''; return { address: /^[0-9A-Za-z]+$/.test(a) ? a : '', value: whole(o.value) } }
    const confirmed = Number(t.confirmations) > 0
    const [inputs, outputs] = [array(t.vin).map(object), array(t.vout).map(object).map((o, n) => { if (Number(o.n ?? 0) !== n) throw new Error('The transaction makes no sense'); return party(o) })]
    return checked({
      // Zeros are left out.
      id: String(t.txid), inputs: inputs.map((i) => ({ ...party(i), txid: String(i.txid), vout: Number(i.vout ?? 0) })), outputs,
      fee: whole(t.fees), confirmed, height: confirmed ? Number(t.blockHeight) : 0, time: confirmed ? Number(t.blockTime) * 1000 : 0, delay: delayOf(inputs.some((i) => i.coinbase !== undefined), outputs),
    })
  }
  const ask = async (path: string) => object(JSON.parse(await text(path)))
  return {
    genesis: async () => String((await ask('/block-index/0')).blockHash),
    height: async () => number(object((await ask('')).blockbook).bestHeight),
    async one(id) { try { return same(read(await ask(`/tx/${id}`)), id) } catch (e) { if (e instanceof HttpError && [400, 404].includes(e.status) && /not found/i.test(e.body)) return null; throw e } },
    raw: async (id) => String((await ask(`/tx/${id}`)).hex),
    single: () => true,
    async collect(addresses, known) {
      const found = new Map<string, Tx>()
      await inTurn(addresses, 3, async (address) => {
        const own = new Set<string>()
        for (let at = 1; ; at++) {
          const answer = await ask(`/address/${address}?details=txs&pageSize=${PAGE}&page=${at}`)
          const list = array(answer.transactions ?? []).map(read)
          for (const t of list) { found.set(t.id, t); own.add(t.id) }
          if (list.some(known)) return
          if (at >= Number(answer.totalPages ?? 1)) {
            // Pages move when something new arrives while they are read.
            if (own.size < Number(answer.txs)) throw new Error('The server left something out')
            return
          }
          if (at > MOST_PAGES) throw tooMany()
        }
      })
      return [...found.values()]
    },
    // In whole coins for a thousand bytes.
    rate: async (blocks) => Math.round(Number((await ask(`/estimatefee/${blocks}`)).result) * 1e8),
    async send(signed) { await text('/sendtx/', signed) },
  }
}

/** The address of every Blockbook server ends with the version of its interface. */
export const explorerOf = (server: Server): Explorer => (/\/v2\/*$/.test(server.url) ? blockbook(server) : esplora(server))
