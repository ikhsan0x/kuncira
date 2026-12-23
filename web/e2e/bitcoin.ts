// A Bitcoin node for tests, which answers like the block explorers that the apps use. It checks every transaction itself, with
// another library than the apps. With KUNCIRA_BITCOIN_CORE set to the bitcoind program, real nodes check them too.
import { type ChildProcess, spawn } from 'node:child_process'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { secp256k1 } from '@noble/curves/secp256k1.js'
import { Address, NETWORK, OutScript, TEST_NETWORK } from '@scure/btc-signer'
import { crypto, payments, Transaction } from 'bitcoinjs-lib'

const GENESIS: Record<string, string> = { bitcoin: '000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f', 'bitcoin-testnet4': '00000000da84f2bafbbc53dee25a72ae507ff4914b867c565be350b0da8bf043' }
type Kept = { tx: Transaction; from: { script: Uint8Array; value: bigint }[]; height: number; time: number }
type Answer = { status: number; body: string }
const [hex, bytes] = [(b: Uint8Array) => Buffer.from(b).toString('hex'), (s: string) => new Uint8Array(Buffer.from(s, 'hex'))]
const idOf = (input: { hash: Uint8Array }) => hex(input.hash.slice().reverse())
const json = (value: unknown): Answer => ({ status: 200, body: JSON.stringify(value) })
class Rejected extends Error {}

export class BitcoinNode {
  kept = new Map<string, Kept>()
  height = 1000
  fees: Record<string, number> = { 1: 12.5, 2: 10.2, 3: 6, 6: 4.018, 144: 1.107, 1008: 0.2 }
  /** Accepts transactions and forgets them. */
  loses = false
  /** Whether it answers for many addresses at once, as mempool.space does. */
  bulk = true
  /** How many transactions fit on one page. */
  page = 25
  readonly #id: string
  readonly #core: Core | undefined
  #salt = 0

  constructor(id = 'bitcoin', core?: Core) { this.#id = id; this.#core = core }
  #net = () => (this.#id === 'bitcoin' ? NETWORK : TEST_NETWORK)
  scriptOf = (address: string) => OutScript.encode(Address(this.#net()).decode(address))
  #addressOf(script: Uint8Array) { try { return Address(this.#net()).encode(OutScript.decode(script)) } catch { return undefined } }

  /** Someone else pays this address. */
  async fund(address: string, value: bigint, confirmed = true): Promise<string> {
    const script = this.scriptOf(address)
    let tx = new Transaction()
    if (this.#core) tx = Transaction.fromHex(await this.#core.pay(script, value))
    else {
      tx.version = 2
      tx.addInput(crypto.sha256(Buffer.from(`coin ${this.#salt++}`)), 0, 0xffffffff)
      tx.addOutput(script, value)
      tx.addOutput(payments.p2pkh({ hash: new Uint8Array(20).fill(9) }).output!, 777_777n)
    }
    const from = { script: payments.p2pkh({ hash: new Uint8Array(20).fill(7) }).output!, value: tx.outs.reduce((n, o) => n + o.value, 0n) + 500n }
    this.kept.set(tx.getId(), { tx, from: tx.ins.map(() => from), height: 0, time: 0 })
    if (confirmed) await this.mine()
    return tx.getId()
  }
  async mine() {
    await this.#core?.mine()
    this.height++
    for (const k of this.kept.values()) if (!k.height) { k.height = this.height; k.time = Math.floor(Date.now() / 1000) }
  }
  /** What an address holds. */
  balance(address: string) {
    const script = hex(this.scriptOf(address))
    let sum = 0n
    for (const [id, { tx }] of this.kept) tx.outs.forEach((o, i) => { if (hex(o.script) === script && !this.#spender(id, i)) sum += o.value })
    return sum
  }
  #spender = (id: string, vout: number) => [...this.kept].find(([, { tx }]) => tx.ins.some((i) => idOf(i) === id && i.index === vout))?.[0]

  async accept(text: string): Promise<string> {
    const tx = Transaction.fromHex(text)
    const id = tx.getId()
    if (this.kept.has(id)) throw new Rejected('-27: Transaction outputs already in utxo set')
    const from = tx.ins.map((input) => {
      const spent = this.kept.get(idOf(input))?.tx.outs[input.index]
      if (!spent) throw new Rejected('-25: bad-txns-inputs-missingorspent')
      const other = this.#spender(idOf(input), input.index)
      if (other) throw new Rejected(this.kept.get(other)!.height ? '-25: bad-txns-inputs-missingorspent' : '-26: insufficient fee, rejecting replacement')
      return spent
    })
    tx.ins.forEach((input, i) => {
      const [signature, key] = input.witness as [Uint8Array, Uint8Array]
      const own = payments.p2wpkh({ pubkey: key }).output!
      const digest = tx.hashForWitnessV0(i, payments.p2pkh({ pubkey: key }).output!, from[i]!.value, signature.at(-1)!)
      if (hex(own) !== hex(from[i]!.script) || signature.at(-1) !== 1 || !secp256k1.verify(signature.slice(0, -1), digest, key, { prehash: false, format: 'der', lowS: true })) throw new Rejected('-26: mandatory-script-verify-flag-failed')
    })
    const fee = from.reduce((n, o) => n + o.value, 0n) - tx.outs.reduce((n, o) => n + o.value, 0n)
    if (tx.locktime > this.height) throw new Rejected('-26: non-final')
    if (tx.outs.some((o) => o.value < (o.script.length === 22 ? 294n : o.script.length === 34 ? 330n : o.script.length === 23 ? 540n : 546n))) throw new Rejected('-26: dust')
    if (Number(fee) * 10 < tx.virtualSize()) throw new Rejected('-26: min relay fee not met')
    await this.#core?.send(text)
    if (!this.loses) this.kept.set(id, { tx, from, height: 0, time: 0 })
    return id
  }

  #show([txid, { tx, from, height, time }]: [string, Kept]) {
    const party = (o: { script: Uint8Array; value: bigint }) => { const address = this.#addressOf(o.script); return { scriptpubkey: hex(o.script), ...(address ? { scriptpubkey_address: address } : {}), value: Number(o.value) } }
    return {
      txid, version: tx.version, locktime: tx.locktime, vin: tx.ins.map((i, n) => ({ txid: idOf(i), vout: i.index, prevout: party(from[n]!), sequence: i.sequence })), vout: tx.outs.map(party), weight: tx.weight(),
      fee: Number(from.reduce((n, o) => n + o.value, 0n) - tx.outs.reduce((n, o) => n + o.value, 0n)), status: height ? { confirmed: true, block_height: height, block_time: time } : { confirmed: false },
    }
  }
  /** Newest first, and those that wait for a block before all others. */
  #list(addresses: string[]) {
    const scripts = new Set(addresses.map((a) => hex(this.scriptOf(a))))
    return [...this.kept].reverse().filter(([, { tx, from }]) => [...from, ...tx.outs].some((o) => scripts.has(hex(o.script)))).sort(([, a], [, b]) => (b.height || Infinity) - (a.height || Infinity) || 0)
  }

  async answer(path: string, query: URLSearchParams, post?: string): Promise<Answer> {
    const [kind, name, ...rest] = path.split('/').slice(1)
    if (path === '/block-height/0') return { status: 200, body: GENESIS[this.#id]! }
    if (path === '/blocks/tip/height') return { status: 200, body: String(this.height) }
    if (path === '/fee-estimates') return { status: 203, body: JSON.stringify(this.fees) }
    if (kind === 'addresses' && this.bulk) {
      const list = this.#list(JSON.parse(post!) as string[])
      const at = query.get('after_txid') ? list.findIndex(([id]) => id === query.get('after_txid')) + 1 : 0
      return query.get('after_txid') && !at ? { status: 422, body: 'after_txid not found' } : json(list.slice(at, at + this.page).map((k) => this.#show(k)))
    }
    if (kind === 'address' && rest[0] === 'txs') {
      const list = this.#list([name!])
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
    if (kind === 'tx') return !found ? { status: 404, body: 'Transaction not found' } : rest[0] === 'hex' ? { status: 200, body: found.tx.toHex() } : json(this.#show([name!, found]))
    return { status: 404, body: `endpoint does not exist "${path}"` }
  }
}

/** Real Bitcoin Core on a private chain. Scripts are the same on every network, so a wallet for the main network can be tested with it. */
export class Core {
  readonly #port: number
  readonly #process: ChildProcess
  readonly #dir: string
  #address = ''
  private constructor(port: number, process: ChildProcess, dir: string) { this.#port = port; this.#process = process; this.#dir = dir }
  static async start(program: string, port = 18600): Promise<Core> {
    const dir = mkdtempSync(join(tmpdir(), 'kuncira-core-'))
    const node = spawn(program, ['-regtest', `-datadir=${dir}`, `-rpcport=${port}`, '-rpcuser=test', '-rpcpassword=test', '-listen=0', '-fallbackfee=0.00001', '-txindex=1', '-printtoconsole=0'], { stdio: 'ignore' })
    const core = new Core(port, node, dir)
    for (let i = 0; ; i++) { try { await core.call('getblockcount'); break } catch (e) { if (i > 100) throw e; await new Promise((r) => setTimeout(r, 200)) } }
    await core.call('createwallet', 'miner')
    core.#address = await core.call('getnewaddress') as string
    // New coins can be spent after 100 blocks. The wallet's transactions name the height of the test node, so go beyond it.
    await core.call('generatetoaddress', 1100, core.#address)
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
    const { address } = await this.call('decodescript', hex(script)) as { address: string }
    const id = await this.call('sendtoaddress', address, Number(value) / 1e8) as string
    return this.call('getrawtransaction', id) as Promise<string>
  }
  mine = () => this.call('generatetoaddress', 1, this.#address)
  send = (raw: string) => this.call('sendrawtransaction', raw)
}
export { bytes, hex }
