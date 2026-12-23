// A Dogecoin node for tests, which answers like each of the free servers that the apps use. It checks every transaction itself. With
// KUNCIRA_DOGECOIN_CORE set to the dogecoind program, a real node checks them too.
import { type Answer, BitcoinNode, type Core, hex, idOf, json, type Kept, Rejected } from './bitcoin.ts'

const coins = (n: bigint) => { const text = (n < 0n ? -n : n).toString().padStart(9, '0'); return `${n < 0n ? '-' : ''}${text.slice(0, -8)}.${text.slice(-8)}` }
const sum = (list: { value: bigint }[]) => list.reduce((n, o) => n + o.value, 0n)
const made = (k: Kept) => k.tx.ins[0]!.index === 0xffffffff

export class DogecoinNode extends BitcoinNode {
  constructor(id = 'dogecoin', core?: Core) { super(id, core); this.fees = { 2: 50_837, 5: 14_000, 20: 13_954 } }
  #confirmations = (k: Kept) => (k.height ? this.height - k.height + 1 : 0)
  #fee = (k: Kept) => (made(k) ? 0n : sum(k.from) - sum(k.tx.outs))
  /** The coins of an address that nothing has spent, the oldest first. */
  #unspent(address: string) {
    const script = hex(this.scriptOf(address))
    return [...this.kept].flatMap(([id, k]) => k.tx.outs.flatMap((o, index) => (hex(o.script) === script && !this.spender(id, index) ? [{ id, index, value: o.value, k }] : [])))
  }
  #rate = (blocks: number) => this.fees[String(blocks <= 2 ? 2 : blocks <= 5 ? 5 : 20)]!

  /** SoChain: lists of ten, and amounts in whole coins. */
  answerSochain(path: string): Answer {
    const [what, , name = '', page = '1'] = path.split('/').slice(1)
    const good = (data: object): Answer => json({ status: 'success', data })
    const bad: Answer = { status: 404, body: '{"status":"fail","data":{"error_message":"Not found."}}' }
    const part = <T>(list: T[]) => list.slice((Number(page) - 1) * 10, Number(page) * 10)
    if (what === 'transaction') {
      const k = this.kept.get(name)
      if (!k) return bad
      return good({
        hash: name, confirmations: this.#confirmations(k), block_height: k.height || null, time: k.time || Math.floor(Date.now() / 1000), fee: coins(this.#fee(k)),
        inputs: k.tx.ins.map((i, index) => (made(k) ? { index, value: '0.00000000', address: null, previous_output: null } : { index, value: coins(k.from[index]!.value), address: this.addressOf(k.from[index]!.script) ?? null, previous_output: { hash: idOf(i), index: i.index } })),
        outputs: k.tx.outs.map((o, index) => ({ index, value: coins(o.value), address: this.addressOf(o.script) ?? null })),
      })
    }
    try { this.scriptOf(name) } catch { return bad }
    const unspent = this.#unspent(name)
    if (what === 'balance') return good({ confirmed: coins(sum(unspent.filter((u) => u.k.height))), unconfirmed: coins(sum(unspent.filter((u) => !u.k.height))) })
    if (what === 'unspent_outputs') return good({ outputs: part(unspent).map((u) => ({ hash: u.id, index: u.index, address: name, value: coins(u.value), block: u.k.height || null, tx_hex: u.k.tx.toHex() })) })
    if (what === 'transactions') return good({ transactions: part(this.list([name])).map(([hash, k]) => ({ hash, time: k.time, block: k.height || null })) })
    return bad
  }

  /** Dogecoin Core. */
  async answerCore(body: string): Promise<Answer> {
    const { id, method, params } = JSON.parse(body) as { id: number; method: string; params: unknown[] }
    const run = async (): Promise<unknown> => {
      if (method === 'getblockhash') return this.rules.genesis
      if (method === 'getblockcount') return this.height
      if (method === 'estimatesmartfee') return { feerate: this.#rate(Number(params[0])) / 1e5, blocks: params[0] }
      if (method === 'sendrawtransaction') { try { return await this.accept(String(params[0])) } catch (e) { throw e instanceof Rejected ? e : new Rejected('-22: TX decode failed') } }
      if (method !== 'getrawtransaction') throw new Rejected('-32601: method is not available')
      const found = this.kept.get(String(params[0]))
      if (!found) throw new Rejected('-5: No such mempool or blockchain transaction. Use gettransaction for wallet transactions.')
      return found.tx.toHex()
    }
    try { return json({ jsonrpc: '2.0', id, result: await run() }) } catch (e) { const [code, message] = (e as Error).message.split(/: (.*)/s); return json({ jsonrpc: '2.0', id, error: { code: Number(code), message } }) }
  }

  /** BlockCypher. */
  async answerCypher(path: string, query: URLSearchParams, post?: string): Promise<Answer> {
    const [kind, name = '', part] = path.split('/').slice(1)
    const show = ([hash, k]: [string, Kept]) => ({
      hash, confirmations: this.#confirmations(k), block_height: k.height || -1, ...(k.height ? { confirmed: new Date(k.time * 1000).toISOString() } : {}), fees: Number(this.#fee(k)), ...(query.has('includeHex') ? { hex: k.tx.toHex() } : {}),
      inputs: k.tx.ins.map((i, n) => (made(k) ? { output_index: -1 } : { prev_hash: idOf(i), output_index: i.index, output_value: Number(k.from[n]!.value), addresses: [this.addressOf(k.from[n]!.script)] })),
      outputs: k.tx.outs.map((o) => { const address = this.addressOf(o.script); return { value: Number(o.value), addresses: address ? [address] : null } }),
    })
    if (!kind) return json({ name: 'DOGE.main', height: this.height, high_fee_per_kb: this.#rate(2) * 1000, medium_fee_per_kb: this.#rate(5) * 1000, low_fee_per_kb: this.#rate(20) * 1000 })
    if (path === '/blocks/0') return json({ hash: this.rules.genesis })
    if (path === '/txs/push') {
      try { await this.accept((JSON.parse(post!) as { tx: string }).tx); return { status: 201, body: '{}' } } catch (e) {
        const text = (e as Error).message
        return text.startsWith('-27') ? { status: 409, body: '{"error":"Transaction with hash already exists."}' } : { status: 400, body: JSON.stringify({ error: `Error validating transaction: ${text}.` }) }
      }
    }
    if (kind === 'txs') { const k = this.kept.get(name); return k ? json(show([name, k])) : { status: 404, body: JSON.stringify({ error: `Transaction ${name} not found.` }) } }
    if (part === 'full') return json({ txs: this.list([name]).slice(0, Number(query.get('limit'))).map(show) })
    const unspent = this.#unspent(name)
    if (part === 'balance') return json({ final_balance: Number(sum(unspent.map((u) => u))) })
    const list = (settled: boolean) => unspent.filter((u) => !!u.k.height === settled).map((u) => ({ tx_hash: u.id, tx_output_n: u.index, value: Number(u.value), block_height: u.k.height || -1, confirmations: this.#confirmations(u.k) }))
    return json({ address: name, ...(list(true).length ? { txrefs: list(true) } : {}), ...(list(false).length ? { unconfirmed_txrefs: list(false) } : {}) })
  }

  /** Blockbook, with the questions that only this coin needs. */
  override async answerBook(path: string, query: URLSearchParams, post?: string): Promise<Answer> {
    const [kind, name = ''] = path.split('/').slice(1)
    const unspent = kind === 'utxo' || query.get('details') === 'basic' ? this.#unspent(name) : []
    if (kind === 'utxo') return json(unspent.map((u) => ({ txid: u.id, ...(u.index ? { vout: u.index } : {}), value: String(u.value), ...(u.k.height ? { height: u.k.height } : {}), confirmations: this.#confirmations(u.k) })))
    if (query.get('details') === 'basic') return json({ balance: String(sum(unspent.filter((u) => u.k.height))), unconfirmedBalance: String(sum(unspent.filter((u) => !u.k.height))) })
    return super.answerBook(path, query, post)
  }

  /** Finds the language of a server by its address. */
  async at(url: URL, post?: string): Promise<Answer> {
    const [, start, path = ''] = /^(\/w\d+)?(.*)$/.exec(url.pathname)!
    void start
    if (url.hostname === 'api.blockcypher.com') return this.answerCypher(path.replace('/v1/doge/main', '').replace(/^\/$/, ''), url.searchParams, post)
    if (path.startsWith('/api/v3')) return this.answerSochain(path.slice(7))
    if (path.startsWith('/api/v2')) return this.answerBook(path.slice(7), url.searchParams, post)
    return this.answerCore(post!)
  }
}
