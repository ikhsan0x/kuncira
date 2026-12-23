// A server of the XRP Ledger for tests. The small one checks every payment with the official library. With KUNCIRA_XRPLD set to the
// xrpld program, a real server on a private ledger does everything.
import { type ChildProcess, spawn } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { decode, hashes, verifySignature, Wallet } from 'xrpl'

type Json = Record<string, unknown>
export type Answer = { status: number; body: string }
const [NEEDS_TAG, EPOCH] = [0x0002_0000, 946_684_800]
/** What tests ask of a server, small or real. */
export interface Ledger {
  /** What every account keeps, and more for everything it owns. */
  readonly base: bigint
  call(method: string, params: Json): Promise<Json>
  /** Closes ledgers, which makes everything in them final. */
  close(count?: number): Promise<void>
  fund(address: string, amount: bigint, tag?: number): Promise<void>
  balance(address: string): Promise<bigint>
  /** A new account whose owner requires a destination tag. */
  exchange(): Promise<string>
}
/** Answers like the servers that the apps use. */
export async function answer(ledger: Ledger, body: string): Promise<Answer> {
  const { method, params: [params = {}] = [] } = JSON.parse(body) as { method: string; params?: Json[] }
  return { status: 200, body: JSON.stringify({ result: await ledger.call(method, params) }) }
}

type Account = { balance: bigint; sequence: number; flags: number; owned: number }
type Payment = { Account: string; Destination: string; Amount: string; Fee: string; Sequence: number; LastLedgerSequence: number; DestinationTag?: number; TransactionType: string; Flags: number }
type Kept = { tx: Payment; hash: string; result: string; ledger: number; date: number }
export class XrpLedger implements Ledger {
  readonly base = 1_000_000n
  readonly #more = 200_000n
  accounts = new Map<string, Account>()
  #open = new Map<string, Account>()
  kept: Kept[] = []
  index = 1000
  fee = 10
  #id: number
  constructor(id = 0) { this.#id = id }
  #copy = (from: Map<string, Account>) => new Map([...from].map(([k, v]) => [k, { ...v }]))
  #locked = (a: Account) => this.base + BigInt(a.owned) * this.#more

  /** Tries a payment on the open ledger. For real, it changes the accounts. */
  #run(tx: Payment, real: boolean): string {
    const [from, to, amount, fee] = [this.#open.get(tx.Account), this.#open.get(tx.Destination), BigInt(tx.Amount), BigInt(tx.Fee)]
    if (tx.TransactionType !== 'Payment' || tx.Account === tx.Destination) return 'temREDUNDANT'
    if (!from) return 'terNO_ACCOUNT'
    if (tx.Sequence !== from.sequence) return tx.Sequence < from.sequence ? 'tefPAST_SEQ' : 'terPRE_SEQ'
    if (tx.LastLedgerSequence < this.index + 1) return 'tefMAX_LEDGER'
    if (fee < BigInt(this.fee)) return 'telINSUF_FEE_P'
    if (!to && amount < this.base) return 'tecNO_DST_INSUF_XRP'
    if (to && to.flags & NEEDS_TAG && tx.DestinationTag === undefined) return 'tecDST_TAG_NEEDED'
    if (from.balance - fee - amount < this.#locked(from)) return 'tecUNFUNDED_PAYMENT'
    if (real) {
      from.balance -= amount + fee
      from.sequence++
      if (to) to.balance += amount
      else this.#open.set(tx.Destination, { balance: amount, sequence: this.index, flags: 0, owned: 0 })
    }
    return 'tesSUCCESS'
  }
  async call(method: string, p: Json): Promise<Json> {
    const good = (more: Json): Json => ({ ...more, status: 'success' })
    const bad = (error: string, more: Json = {}): Json => ({ error, status: 'error', ...more })
    if (method === 'server_state') return good({ state: { network_id: this.#id, complete_ledgers: `500-${this.index}`, validated_ledger: { seq: this.index, reserve_base: Number(this.base), reserve_inc: Number(this.#more), base_fee: 10 } } })
    if (method === 'fee') return good({ drops: { base_fee: '10', minimum_fee: '10', open_ledger_fee: String(this.fee) } })
    if (method === 'account_info') {
      const a = (p.ledger_index === 'current' ? this.#open : this.accounts).get(String(p.account))
      return a ? good({ account_data: { Account: p.account, Balance: String(a.balance), Sequence: a.sequence, Flags: a.flags, OwnerCount: a.owned } }) : bad('actNotFound')
    }
    if (method === 'simulate') return good({ applied: false, engine_result: this.#run(p.tx_json as Payment, false) })
    if (method === 'submit') {
      let tx: Payment
      try { tx = decode(String(p.tx_blob)) as unknown as Payment } catch { return bad('invalidTransaction') }
      const code = !verifySignature(String(p.tx_blob)) ? 'temBAD_SIGNATURE' : this.#run(tx, true)
      if (code === 'tesSUCCESS') this.kept.push({ tx, hash: hashes.hashSignedTx(String(p.tx_blob)), result: code, ledger: 0, date: 0 })
      return good({ engine_result: code, engine_result_message: 'A message.' })
    }
    const show = (k: Kept) => ({ ...k.tx, hash: k.hash, date: k.date })
    if (method === 'tx') {
      const found = this.kept.find((k) => k.hash === p.transaction)
      if (found) return good({ ...show(found), validated: found.ledger > 0, ...(found.ledger ? { meta: { TransactionResult: found.result, delivered_amount: found.tx.Amount } } : {}) })
      return bad('txnNotFound')
    }
    if (method === 'account_tx') return good({ transactions: this.kept.filter((k) => k.ledger && [k.tx.Account, k.tx.Destination].includes(String(p.account))).reverse().slice(0, Number(p.limit)).map((k) => ({ tx: show(k), meta: { TransactionResult: k.result, delivered_amount: k.tx.Amount }, validated: true })) })
    return bad('unknownCmd')
  }
  async close(count = 1) {
    for (const k of this.kept) if (!k.ledger) { k.ledger = this.index + 1; k.date = Math.floor(Date.now() / 1000) - EPOCH }
    this.accounts = this.#copy(this.#open)
    this.index += count
  }
  async fund(address: string, amount: bigint, tag?: number) {
    const a = this.#open.get(address) ?? { balance: 0n, sequence: this.index, flags: 0, owned: 0 }
    this.#open.set(address, { ...a, balance: a.balance + amount })
    this.kept.push({ tx: { TransactionType: 'Payment', Flags: 0, Account: 'rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh', Destination: address, Amount: String(amount), Fee: '10', Sequence: 1, LastLedgerSequence: 1, ...(tag === undefined ? {} : { DestinationTag: tag }) }, hash: createHash('sha256').update(`fund ${this.kept.length}`).digest('hex').toUpperCase(), result: 'tesSUCCESS', ledger: 0, date: 0 })
    await this.close()
  }
  balance = async (address: string) => this.accounts.get(address)?.balance ?? 0n
  async exchange() {
    const { classicAddress } = Wallet.generate()
    await this.fund(classicAddress, 50_000_000n)
    this.#open.get(classicAddress)!.flags = NEEDS_TAG
    await this.close()
    return classicAddress
  }
  /** Something that the account owns raises what it has to keep. */
  owns(address: string, count: number) { this.#open.get(address)!.owned = count; this.accounts = this.#copy(this.#open) }
}
/** The real program on a private ledger, whose first account owns all XRP. */
export class RealLedger implements Ledger {
  base = 0n
  readonly #process: ChildProcess
  readonly #dir: string
  readonly #port: number
  private constructor(process: ChildProcess, dir: string, port: number) { this.#process = process; this.#dir = dir; this.#port = port }
  static async start(program: string, port = 18700): Promise<RealLedger> {
    const dir = mkdtempSync(join(tmpdir(), 'kuncira-xrpld-'))
    const sections = { server: 'port_rpc', port_rpc: `port = ${port}\nip = 127.0.0.1\nadmin = 127.0.0.1\nprotocol = http`, node_db: 'type = memory\npath = integration', database_path: dir, ledger_history: 'full', signing_support: 'true', debug_logfile: join(dir, 'debug.log'), voting: 'account_reserve = 1000000\nowner_reserve = 200000', ssl_verify: '0' }
    writeFileSync(join(dir, 'xrpld.cfg'), Object.entries(sections).map(([name, text]) => `[${name}]\n${text}\n`).join('\n'))
    const ledger = new RealLedger(spawn(program, ['-a', '--start', '--conf', join(dir, 'xrpld.cfg')], { stdio: 'ignore' }), dir, port)
    for (let i = 0; ; i++) { try { await ledger.close(3); break } catch (e) { if (i > 100) throw e; await new Promise((r) => setTimeout(r, 200)) } }
    ledger.base = BigInt((((await ledger.call('server_state', {})).state as Json).validated_ledger as Json).reserve_base as number)
    return ledger
  }
  async stop() { this.#process.kill(); await new Promise((r) => this.#process.once('exit', r)); rmSync(this.#dir, { recursive: true, force: true }) }
  async call(method: string, params: Json): Promise<Json> {
    const { result } = await (await fetch(`http://127.0.0.1:${this.#port}`, { method: 'POST', body: JSON.stringify({ method, params: [params] }) })).json() as { result: Json }
    // A private ledger has no number.
    return method === 'server_state' ? { ...result, state: { network_id: 0, ...(result.state as Json) } } : result
  }
  async close(count = 1) { for (let i = 0; i < count; i++) await this.call('ledger_accept', {}) }
  async #send(secret: string, tx_json: Json) {
    const made = await this.call('submit', { secret, tx_json })
    if (made.engine_result !== 'tesSUCCESS') throw new Error(JSON.stringify(made).slice(0, 300))
    await this.close()
  }
  fund = (address: string, amount: bigint, tag?: number) => this.#send('snoPBrXtMeMyMHUVTgbuqAfg1SUTb', { TransactionType: 'Payment', Account: 'rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh', Destination: address, Amount: String(amount), ...(tag === undefined ? {} : { DestinationTag: tag }) })
  async balance(address: string) { const { account_data } = await this.call('account_info', { account: address, ledger_index: 'validated' }); return BigInt(((account_data ?? { Balance: '0' }) as Json).Balance as string) }
  async exchange() {
    const wallet = Wallet.generate()
    await this.fund(wallet.classicAddress, 50_000_000n)
    await this.#send(wallet.seed!, { TransactionType: 'AccountSet', Account: wallet.classicAddress, SetFlag: 1 })
    return wallet.classicAddress
  }
}
