// A TON network for tests. The transactions run in TON's own sandbox, with the real token contract of Tether. It answers like both kinds of free servers.
import { Address, beginCell, Cell, contractAddress, Dictionary, external, loadMessage, toNano, type Transaction } from '@ton/core'
import { Blockchain, createShardAccount, type SendMessageResult } from '@ton/sandbox'
import tether from './fixtures/usdt-ton.json' with { type: 'json' }

const USDT = Address.parse('EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs')
const GENESIS: Record<string, [string, number]> = { ton: ['F6OpKZKqvqeFp6CQmFomXNMfMj2EnaUSOXN+Mh+wVWk=', -239], 'ton-testnet': ['gj+B8wb/AmlPk1z1AhVI484rhrUpgSr2oSFIh56VoSg=', -3] }
const BOX = Cell.fromBase64('te6cckEBAQEAIwAIQgKPRS16Tf10BmtoI2UXclntBXNENb52tf1L1divK3w9aCBrv3Y=')
type Answer = { status: number; body: string }
const json = (value: unknown, status = 200): Answer => ({ status, body: JSON.stringify(value) })
const boxData = (owner: Address, amount: bigint) => beginCell().storeUint(0, 4).storeCoins(amount).storeAddress(owner).storeAddress(USDT).endCell()
export const boxOf = (owner: string) => contractAddress(0, { code: BOX, data: boxData(Address.parse(owner), 0n) })
class Rejected extends Error {}

export class TonNode {
  readonly #id: string
  #chain!: Blockchain
  #seen = new Map<string, Transaction[]>()
  /** Seconds that the network is ahead of this computer. */
  ahead = 0
  /** Accepts messages and forgets them. */
  loses = false
  /** Owners who ask for a memo. */
  exchanges = new Set<string>()
  readonly #started: Promise<void>
  constructor(id = 'ton') { this.#id = id; this.#started = this.#start() }

  async #start() {
    this.#chain = await Blockchain.create()
    const library = Cell.fromBase64(tether.library)
    this.#chain.libs = beginCell().storeDictDirect(Dictionary.empty(Dictionary.Keys.BigUint(256), Dictionary.Values.Cell()).set(BigInt(`0x${library.hash().toString('hex')}`), library)).endCell()
    await this.#chain.setShardAccount(USDT, createShardAccount({ address: USDT, code: Cell.fromBase64(tether.code), data: Cell.fromBase64(tether.data), balance: toNano('1000') }))
  }
  get now() { return Math.floor(Date.now() / 1000) + this.ahead }
  #keep({ transactions }: SendMessageResult) {
    for (const t of transactions) { const at = `0:${t.address.toString(16).padStart(64, '0')}`; this.#seen.set(at, [t, ...(this.#seen.get(at) ?? [])]) }
  }
  /** Somebody else pays. */
  async fund(to: string, amount: bigint, memo?: string) {
    await this.#started
    this.#chain.now = this.now
    const faucet = await this.#chain.treasury('faucet')
    this.#keep(await faucet.send({ to: Address.parse(to), value: amount, bounce: false, body: memo ? beginCell().storeUint(0, 32).storeStringTail(memo).endCell() : undefined }))
  }
  /** Gives an owner USDT, as if it had always been there. */
  async setTokens(owner: string, amount: bigint) {
    await this.#started
    const address = boxOf(owner)
    await this.#chain.setShardAccount(address, createShardAccount({ address, code: BOX, data: boxData(Address.parse(owner), amount), balance: toNano('0.05') }))
  }
  async balance(of: string | Address) { await this.#started; return (await this.#chain.getContract(typeof of === 'string' ? Address.parse(of) : of)).balance }
  async tokens(owner: string) {
    await this.#started
    const { accountState } = await this.#chain.getContract(boxOf(owner))
    if (accountState?.type !== 'active') return 0n
    const s = accountState.state.data!.beginParse(); s.loadUint(4)
    return s.loadCoins()
  }

  #line: Promise<unknown> = Promise.resolve()
  /** One message after another, because the sandbox mixes up those that arrive together. */
  #send(bag: string) { const done = this.#line.then(() => this.#run(bag)); this.#line = done.catch(() => {}); return done }
  async #run(bag: string) {
    const message = loadMessage(Cell.fromBase64(bag).beginParse())
    this.#chain.now = this.now
    if (this.loses) return
    if (message.info.type !== 'external-in') throw new Rejected('External message was not accepted')
    const { accountState } = await this.#chain.getContract(message.info.dest)
    if (!accountState) throw new Rejected('Failed to unpack account state')
    try { this.#keep(await this.#chain.sendMessage(external({ to: message.info.dest, init: message.init, body: message.body }))) } catch (e) {
      throw new Rejected(`External message was not accepted\nCannot run message on account: inbound external message rejected by transaction:\nexitcode=${(e as { exitCode?: number }).exitCode}`)
    }
  }
  async #look(account: string) {
    const c = await this.#chain.getContract(Address.parse(account))
    const state = c.accountState?.type === 'active' ? c.accountState.state : null
    return { active: !!state, exists: !!c.accountState || c.balance > 0n, balance: c.balance, code: state?.code, data: state?.data }
  }
  #list(account: string, limit: number, until?: string) {
    const all = this.#seen.get(Address.parse(account).toRawString()) ?? []
    return all.slice(until ? all.findIndex((t) => String(t.lt) === until) : 0).slice(0, limit)
  }

  /** `host` is the name of the server that was asked. */
  async answer(host: string, path: string, query: URLSearchParams, post?: string): Promise<Answer> {
    await this.#started
    const body = post ? JSON.parse(post) as Record<string, unknown> : {}
    const [genesis, id] = GENESIS[this.#id]!
    if (host.endsWith('tonapi.io')) {
      const [, account, rest] = /^\/v2\/(?:blockchain\/)?accounts\/([^/]+)(\/transactions)?$/.exec(path) ?? []
      if (path === '/v2/blockchain/masterchain-head') return json({ global_id: id, gen_utime: this.now })
      if (path === '/v2/blockchain/message') try { await this.#send(String(body.boc)); return { status: 200, body: '' } } catch (e) { if (e instanceof Rejected) return json({ error: `lite server error, code 0: cannot apply external message to current state : ${e.message}` }, 406); throw e }
      if (account && rest) return json({ transactions: this.#list(account, Number(query.get('limit')) + (query.has('before_lt') ? 1 : 0), query.get('before_lt') ?? undefined).slice(query.has('before_lt') ? 1 : 0).map((t) => ({ lt: Number(t.lt), raw: t.raw.toBoc().toString('hex') })) })
      if (account && !path.includes('/blockchain/')) return json({ address: account, memo_required: this.exchanges.has(Address.parse(account).toRawString()) })
      if (account) { const a = await this.#look(account); return a.exists ? json({ balance: Number(a.balance), status: a.active ? 'active' : 'uninit', ...(a.active ? { code: a.code!.toBoc().toString('hex'), data: a.data!.toBoc().toString('hex') } : {}) }) : json({ error: 'entity not found' }, 404) }
      return json({ error: 'not found' }, 404)
    }
    const good = (result: unknown) => json({ ok: true, result })
    if (path === '/getMasterchainInfo') return good({ init: { root_hash: genesis } })
    if (path === '/getAddressInformation') { const a = await this.#look(query.get('address')!); return good({ balance: String(a.balance), state: a.active ? 'active' : 'uninitialized', code: a.code?.toBoc().toString('base64') ?? '', data: a.data?.toBoc().toString('base64') ?? '', sync_utime: this.now }) }
    if (path === '/getTransactions') return good(this.#list(query.get('address')!, Number(query.get('limit')), query.get('lt') ?? undefined).map((t) => ({ data: t.raw.toBoc().toString('base64') })))
    if (path === '/sendBoc') try { await this.#send(String(body.boc)); return good({ '@type': 'ok' }) } catch (e) { if (e instanceof Rejected) return json({ ok: false, error: `LITE_SERVER_UNKNOWN: cannot apply external message to current state : ${e.message}`, code: 500 }, 500); throw e }
    return json({ ok: false, error: 'not found' }, 404)
  }
}
