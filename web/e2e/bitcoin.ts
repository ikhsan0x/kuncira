// A Bitcoin or Litecoin node for tests, which answers like the block explorers that the apps use. It checks every transaction itself,
// with another library than the apps. With KUNCIRA_BITCOIN_CORE set to the bitcoind program, or KUNCIRA_LITECOIN_CORE to litecoind,
// real nodes check them too.
import { type ChildProcess, spawn } from 'node:child_process'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { secp256k1 } from '@noble/curves/secp256k1.js'
import { bech32m } from '@scure/base'
import { Address, NETWORK, OutScript, TEST_NETWORK } from '@scure/btc-signer'
import { crypto, payments, script as scripts, Transaction } from 'bitcoinjs-lib'

type Rules = { genesis: string; net: typeof NETWORK; dust: bigint; relay: number
  /** Signatures stand inside the inputs, and new coins rest longer. */
  legacy?: true }
const RULES: Record<string, Rules> = {
  bitcoin: { genesis: '000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f', net: NETWORK, dust: 1n, relay: 0.1 },
  'bitcoin-testnet4': { genesis: '00000000da84f2bafbbc53dee25a72ae507ff4914b867c565be350b0da8bf043', net: TEST_NETWORK, dust: 1n, relay: 0.1 },
  litecoin: { genesis: '12a765e31ffd4059bada1e25190f6e98c99d9714d334efa41a195a7e7e04bfe2', net: { bech32: 'ltc', pubKeyHash: 0x30, scriptHash: 0x32, wif: 0xb0 }, dust: 10n, relay: 1 },
  dogecoin: { genesis: '1a91e3dace36e2be3bf030a65679fe821aa1d6ef92e7c9902eb318182c355691', net: { bech32: '', pubKeyHash: 0x1e, scriptHash: 0x16, wif: 0x9e }, dust: 1n, relay: 100, legacy: true },
  'dogecoin-testnet': { genesis: 'bb0a78264637406b6360aad926284d544d7049f45189db5664f3c4d07350559e', net: { bech32: '', pubKeyHash: 0x71, scriptHash: 0xc4, wif: 0xf1 }, dust: 1n, relay: 100, legacy: true },
}
/** `raw` is what a node would show, when that has more than the library can write. `delay` is how many blocks its coins have to rest. */
export type Kept = { tx: Transaction; from: { script: Uint8Array; value: bigint }[]; height: number; time: number; raw?: string; delay: number }
/** Who pays: somebody else, a miner to itself, or somebody from Litecoin's private side. */
export type Payer = 'other' | 'miner' | 'private'
export type Answer = { status: number; body: string }
const [hex, bytes] = [(b: Uint8Array) => Buffer.from(b).toString('hex'), (s: string) => new Uint8Array(Buffer.from(s, 'hex'))]
export const idOf = (input: { hash: Uint8Array }) => hex(input.hash.slice().reverse())
export const json = (value: unknown): Answer => ({ status: 200, body: JSON.stringify(value) })
export class Rejected extends Error {}

export class BitcoinNode {
  kept = new Map<string, Kept>()
  height = 1000
  fees: Record<string, number> = { 1: 12.5, 2: 10.2, 3: 6, 6: 4.018, 144: 1.107, 1008: 0.2 }
  /** Accepts transactions and forgets them. */
  loses = false
  /** Whether it answers for many addresses at once, as mempool.space does. */
  bulk = true
  /** Whether it gives fees for every number of blocks, as mempool.space does for Bitcoin but not its relative for Litecoin. */
  estimates: boolean
  /** How many transactions fit on one page. */
  page = 25
  readonly rules: Rules
  readonly #id: string
  readonly #core: Core | undefined
  #salt = 0

  constructor(id = 'bitcoin', core?: Core) { this.#id = id; this.rules = RULES[id]!; this.#core = core; this.estimates = id !== 'litecoin' }
  scriptOf = (address: string) => OutScript.encode(Address(this.rules.net).decode(address))
  addressOf(script: Uint8Array): string | undefined {
    // The private side has a kind of address that libraries do not know.
    if (script[0] === 0x58 && script.length === 34) return bech32m.encode(this.rules.net.bech32, [8, ...bech32m.toWords(script.slice(2))])
    try { return Address(this.rules.net).encode(OutScript.decode(script)) } catch { return undefined }
  }

  /** Someone else pays this address. */
  async fund(address: string, value: bigint, confirmed = true, payer: Payer = 'other'): Promise<string> {
    const script = this.scriptOf(address)
    const hidden = (n: number) => Uint8Array.of(0x58, 0x20, ...crypto.sha256(Buffer.from(`hidden ${n}`)))
    let tx = new Transaction()
    let raw: string | undefined
    if (this.#core && payer !== 'miner') {
      raw = payer === 'private' ? await this.#core.payPrivately(script, value) : await this.#core.pay(script, value)
      tx = Transaction.fromHex(payer === 'private' ? `${raw.slice(0, 8)}${raw.slice(12, -10)}${raw.slice(-8)}` : raw)
    } else {
      tx.version = 2
      if (payer === 'miner') tx.addInput(new Uint8Array(32), 0xffffffff, 0xffffffff, Uint8Array.of(2, this.#salt++, 0))
      else tx.addInput(crypto.sha256(Buffer.from(`coin ${this.#salt++}`)), 0, 0xffffffff)
      if (payer === 'private') tx.addOutput(hidden(this.#salt), 5_000_000_000n)
      tx.addOutput(script, value)
      if (payer === 'other') tx.addOutput(payments.p2pkh({ hash: new Uint8Array(20).fill(9) }).output!, 777_777n)
      // No signatures, but the mark of the private side, and nothing more to say about it.
      const plain = tx.toHex()
      if (payer === 'private') raw = `${plain.slice(0, 8)}0008${plain.slice(8, -8)}00${plain.slice(-8)}`
    }
    const from = { script: payer === 'private' ? hidden(this.#salt - 1) : payments.p2pkh({ hash: new Uint8Array(20).fill(7) }).output!, value: tx.outs.reduce((n, o) => n + o.value, 0n) + 500n }
    this.kept.set(tx.getId(), { tx, from: tx.ins.map(() => from), height: 0, time: 0, ...(raw ? { raw } : {}), delay: payer === 'miner' ? (this.rules.legacy ? 240 : 100) : payer === 'private' ? 6 : 1 })
    // The real node has put it into a block already.
    if (confirmed) await this.mine(1, payer === 'private')
    return tx.getId()
  }
  async mine(blocks = 1, done = false) {
    if (!done) await this.#core?.mine(blocks)
    this.height++
    for (const k of this.kept.values()) if (!k.height) { k.height = this.height; k.time = Math.floor(Date.now() / 1000) }
    this.height += blocks - 1
  }
  /** What an address holds. */
  balance(address: string) {
    const script = hex(this.scriptOf(address))
    let sum = 0n
    for (const [id, { tx }] of this.kept) tx.outs.forEach((o, i) => { if (hex(o.script) === script && !this.spender(id, i)) sum += o.value })
    return sum
  }
  spender = (id: string, vout: number) => [...this.kept].find(([, { tx }]) => tx.ins.some((i) => idOf(i) === id && i.index === vout))?.[0]

  async accept(text: string): Promise<string> {
    const tx = Transaction.fromHex(text)
    const id = tx.getId()
    if (this.kept.has(id)) throw new Rejected('-27: Transaction outputs already in utxo set')
    const from = tx.ins.map((input) => {
      const before = this.kept.get(idOf(input))
      const spent = before?.tx.outs[input.index]
      if (!spent) throw new Rejected('-25: bad-txns-inputs-missingorspent')
      const other = this.spender(idOf(input), input.index)
      if (other) throw new Rejected(this.kept.get(other)!.height ? '-25: bad-txns-inputs-missingorspent' : '-26: insufficient fee, rejecting replacement')
      if (before!.delay > 1 && (!before!.height || this.height - before!.height + 1 < before!.delay)) throw new Rejected('-26: bad-txns-premature-spend')
      return spent
    })
    tx.ins.forEach((input, i) => {
      const { legacy } = this.rules
      if (legacy ? input.witness.length : input.script.length) throw new Rejected('-26: unexpected-witness')
      const [signature, key] = (legacy ? scripts.decompile(input.script) : input.witness) as [Uint8Array, Uint8Array]
      const old = payments.p2pkh({ pubkey: key }).output!
      const own = legacy ? old : payments.p2wpkh({ pubkey: key }).output!
      const digest = legacy ? tx.hashForSignature(i, old, signature.at(-1)!) : tx.hashForWitnessV0(i, old, from[i]!.value, signature.at(-1)!)
      if (hex(own) !== hex(from[i]!.script) || signature.at(-1) !== 1 || !secp256k1.verify(signature.slice(0, -1), digest, key, { prehash: false, format: 'der', lowS: true })) throw new Rejected('-26: mandatory-script-verify-flag-failed')
    })
    const fee = from.reduce((n, o) => n + o.value, 0n) - tx.outs.reduce((n, o) => n + o.value, 0n)
    if (tx.locktime > this.height) throw new Rejected('-26: non-final')
    if (tx.outs.some((o) => o.value < (this.rules.legacy ? 100_000n : o.script.length === 22 ? 294n : o.script.length === 34 ? 330n : o.script.length === 23 ? 540n : 546n) * this.rules.dust)) throw new Rejected('-26: dust')
    if (Number(fee) < tx.virtualSize() * this.rules.relay) throw new Rejected('-26: min relay fee not met')
    await this.#core?.send(text)
    if (!this.loses) this.kept.set(id, { tx, from, height: 0, time: 0, delay: 1 })
    return id
  }

  #show([txid, { tx, from, height, time }]: [string, Kept]) {
    const party = (o: { script: Uint8Array; value: bigint }) => { const address = this.addressOf(o.script); return { scriptpubkey: hex(o.script), ...(address ? { scriptpubkey_address: address } : {}), value: Number(o.value) } }
    return {
      txid, version: tx.version, locktime: tx.locktime, vin: tx.ins.map((i, n) => ({ txid: idOf(i), vout: i.index, prevout: party(from[n]!), sequence: i.sequence, is_coinbase: i.index === 0xffffffff })), vout: tx.outs.map(party), weight: tx.weight(),
      fee: Number(from.reduce((n, o) => n + o.value, 0n) - tx.outs.reduce((n, o) => n + o.value, 0n)), status: height ? { confirmed: true, block_height: height, block_time: time } : { confirmed: false },
    }
  }
  /** The same in the words of Blockbook, which leaves zeros out. */
  #showBook([txid, { tx, from, height, time, raw }]: [string, Kept]) {
    const party = (o: { script: Uint8Array; value: bigint }, n: number) => { const address = this.addressOf(o.script); return { n, value: String(o.value), addresses: [address ?? 'OP_RETURN (a note)'], isAddress: !!address } }
    const sum = (list: { value: bigint }[]) => list.reduce((n, o) => n + o.value, 0n)
    return {
      txid, version: tx.version, vin: tx.ins.map((i, n) => (i.index === 0xffffffff ? { sequence: i.sequence, n, isAddress: false, coinbase: '03' } : { txid: idOf(i), ...(i.index ? { vout: i.index } : {}), sequence: i.sequence, ...party(from[n]!, n) })), vout: tx.outs.map(party),
      ...(height ? { blockHeight: height, confirmations: this.height - height + 1, blockTime: time } : { blockHeight: -1, confirmations: 0, blockTime: 0 }), value: String(sum(tx.outs)), fees: String(sum(from) - sum(tx.outs)), hex: raw ?? tx.toHex(),
    }
  }
  /** Newest first, and those that wait for a block before all others. */
  list(addresses: string[]) {
    const scripts = new Set(addresses.map((a) => hex(this.scriptOf(a))))
    return [...this.kept].reverse().filter(([, { tx, from }]) => [...from, ...tx.outs].some((o) => scripts.has(hex(o.script)))).sort(([, a], [, b]) => (b.height || Infinity) - (a.height || Infinity) || 0)
  }

  /** Answers like a Blockbook server. */
  async answerBook(path: string, query: URLSearchParams, post?: string): Promise<Answer> {
    const [kind, name = ''] = path.split('/').slice(1)
    const failed = (error: string): Answer => ({ status: 400, body: JSON.stringify({ error }) })
    if (!kind) return json({ blockbook: { bestHeight: this.height }, backend: { blocks: this.height } })
    if (path === '/block-index/0') return json({ blockHash: this.rules.genesis })
    if (kind === 'estimatefee') return json({ result: (this.#fee(Number(name)) / 1e5).toFixed(8).replace(/0+$/, '') })
    if (path === '/sendtx/') { try { return json({ result: await this.accept(post!) }) } catch (e) { return failed(e instanceof Rejected ? e.message : '-22: TX decode failed') } }
    if (kind === 'tx') { const found = this.kept.get(name); return found ? json(this.#showBook([name, found])) : failed(`Transaction '${name}' not found`) }
    if (kind !== 'address') return { status: 404, body: '' }
    const [list, size] = [this.list([name]), Number(query.get('pageSize'))]
    const pages = Math.max(1, Math.ceil(list.length / size))
    const page = Math.min(Number(query.get('page') ?? 1), pages)
    const shown = list.slice((page - 1) * size, page * size).map((k) => this.#showBook(k))
    return json({ page, totalPages: pages, itemsOnPage: size, address: name, txs: list.filter(([, k]) => k.height).length, unconfirmedTxs: list.filter(([, k]) => !k.height).length, ...(shown.length ? { transactions: shown } : {}) })
  }
  #fee = (blocks: number) => this.fees[String(Object.keys(this.fees).map(Number).sort((a, b) => b - a).find((n) => n <= blocks) ?? 1)]!

  async answer(path: string, query: URLSearchParams, post?: string): Promise<Answer> {
    const [kind, name, ...rest] = path.split('/').slice(1)
    if (path === '/block-height/0') return { status: 200, body: this.rules.genesis }
    if (path === '/blocks/tip/height') return { status: 200, body: String(this.height) }
    if (path === '/v1/fees/recommended') return json({ fastestFee: this.#fee(2), halfHourFee: this.#fee(3), hourFee: this.#fee(6), economyFee: this.#fee(144), minimumFee: 0.1 })
    if (path === '/fee-estimates' && this.estimates) return { status: 203, body: JSON.stringify(this.fees) }
    if (kind === 'addresses' && this.bulk) {
      const list = this.list(JSON.parse(post!) as string[])
      const at = query.get('after_txid') ? list.findIndex(([id]) => id === query.get('after_txid')) + 1 : 0
      return query.get('after_txid') && !at ? { status: 422, body: 'after_txid not found' } : json(list.slice(at, at + this.page).map((k) => this.#show(k)))
    }
    if (kind === 'address' && rest[0] === 'txs') {
      const list = this.list([name!])
      const settled = list.filter(([, k]) => k.height)
      if (rest[1] === 'chain') { const at = settled.findIndex(([id]) => id === rest[2]) + 1; return json(settled.slice(at, at + 25).map((k) => this.#show(k))) }
      return json([...list.filter(([, k]) => !k.height), ...settled.slice(0, 25)].map((k) => this.#show(k)))
    }
    if (kind === 'tx' && post !== undefined) {
      try { return { status: 200, body: await this.accept(post) } } catch (e) {
        const [code, message] = e instanceof Rejected ? e.message.split(': ') as [string, string] : ['-22', 'TX decode failed']
        return { status: 400, body: this.bulk ? `sendrawtransaction RPC error: ${JSON.stringify({ code: Number(code), message })}` : `sendrawtransaction RPC error ${code}: ${message}` }
      }
    }
    const found = kind === 'tx' ? this.kept.get(name!) : undefined
    if (kind === 'tx') return !found ? { status: 404, body: 'Transaction not found' } : rest[0] === 'hex' ? { status: 200, body: found.raw ?? found.tx.toHex() } : json(this.#show([name!, found]))
    return { status: 404, body: `endpoint does not exist "${path}"` }
  }
}

/** Real Bitcoin Core, Litecoin Core or Dogecoin Core on a private chain. Scripts are the same on every network, so a wallet for the main network can be tested with it. */
export class Core {
  readonly #port: number
  readonly #process: ChildProcess
  readonly #dir: string
  #address = ''
  private constructor(port: number, process: ChildProcess, dir: string) { this.#port = port; this.#process = process; this.#dir = dir }
  static async start(program: string, port = 18600): Promise<Core> {
    const dir = mkdtempSync(join(tmpdir(), 'kuncira-core-'))
    const node = spawn(program, ['-regtest', `-datadir=${dir}`, `-rpcport=${port}`, '-rpcuser=test', '-rpcpassword=test', '-listen=0', `-fallbackfee=${program.endsWith('dogecoind') ? 0.01 : 0.0001}`, '-acceptnonstdtxn=0', '-txindex=1', '-printtoconsole=0'], { stdio: 'ignore' })
    const core = new Core(port, node, dir)
    for (let i = 0; ; i++) { try { await core.call('getblockcount'); break } catch (e) { if (i > 100) throw e; await new Promise((r) => setTimeout(r, 200)) } }
    // Dogecoin Core opens a wallet by itself.
    const { subversion } = await core.call('getnetworkinfo') as { subversion: string }
    if (!subversion.includes('Shibetoshi')) await core.call('createwallet', 'miner')
    core.#address = await core.call('getnewaddress') as string
    // New coins can be spent after 100 blocks.
    await core.call('generatetoaddress', 120, core.#address)
    if (subversion.includes('Litecoin')) {
      // The private side starts at block 432, and that block must already bring coins into it.
      await core.mine(311)
      await core.call('sendtoaddress', await core.call('getnewaddress', '', 'mweb'), 50)
      await core.mine(2)
    }
    return core
  }
  async stop() { this.#process.kill(); await new Promise((r) => this.#process.once('exit', r)); rmSync(this.#dir, { recursive: true, force: true }) }
  async call(method: string, ...params: unknown[]): Promise<unknown> {
    const res = await fetch(`http://127.0.0.1:${this.#port}`, { method: 'POST', headers: { authorization: `Basic ${Buffer.from('test:test').toString('base64')}` }, body: JSON.stringify({ id: 1, method, params }) })
    const { result, error } = await res.json() as { result: unknown; error: { code: number; message: string } | null }
    if (error) throw new Rejected(`${error.code}: ${error.message}`)
    return result
  }
  async pay(script: Uint8Array, value: bigint): Promise<string> {
    const id = await this.call('sendtoaddress', await this.#addressOf(script), Number(value) / 1e8) as string
    return this.call('getrawtransaction', id) as Promise<string>
  }
  async #addressOf(script: Uint8Array) { const { address, addresses } = await this.call('decodescript', hex(script)) as { address?: string; addresses?: string[] }; return address ?? addresses![0]! }
  /** Pays from Litecoin's private side, and gives the transaction that brings the coins out. */
  async payPrivately(script: Uint8Array, value: bigint): Promise<string> {
    const coins = async () => (await this.call('listunspent') as { txid: string; vout: number; address: string }[]).filter((c) => !c.address.startsWith('tmweb1')).map(({ txid, vout }) => ({ txid, vout }))
    // Only private coins are left to choose from.
    const open = await coins()
    await this.call('lockunspent', false, open)
    try { await this.call('sendtoaddress', await this.#addressOf(script), Number(value) / 1e8) } finally { await this.call('lockunspent', true, open) }
    const [block] = await this.mine() as string[]
    const { tx } = await this.call('getblock', block) as { tx: string[] }
    return this.call('getrawtransaction', tx.at(-1)) as Promise<string>
  }
  mine = (blocks = 1) => this.call('generatetoaddress', blocks, this.#address)
  send = (raw: string) => this.call('sendrawtransaction', raw)
}
export { bytes, hex }
