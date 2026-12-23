import { mnemonicToSeedSync } from '@scure/bip39'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { answer, type Ledger, RealLedger, XrpLedger } from '../e2e/xrp'
import { KINDS, otherKind } from '../src/lib/chain'
import { type Family, networkById } from '../src/lib/chain/networks'
import { Refused, type TransferRequest } from '../src/lib/chain/types'
import { covers } from '../src/lib/chain/xrp/chain'
import { decodePayment, encodePayment, verifySigned } from '../src/lib/chain/xrp/transaction'
import { newMnemonic } from '../src/lib/vault/entropy'
import { SIGNERS } from '../src/lib/vault/signers'
import vectors from '../../shared/test-vectors/xrp.json'

const network = networkById('xrp')!
const kind = KINDS.xrp
const XRP = 1_000_000n

describe('shared vectors', () => {
  it('accounts and addresses', () => {
    for (const v of vectors.accounts) {
      const owners = SIGNERS[v.family as Family].addresses(mnemonicToSeedSync(v.mnemonic), 10)
      for (const a of v.accounts) { expect(owners[a.index]).toBe(a.address); expect(kind.check(a.address).address).toBe(a.address) }
    }
    for (const v of vectors.addresses.accept) { const found = kind.check(` ${v.input}\n`); expect([found.address, found.address && found.memo], v.input).toEqual([v.address, (v as { tag?: string }).tag]) }
    for (const v of vectors.addresses.reject) expect(kind.check(v.input).problem, v.input).toBe(v.reason)
    const { address } = vectors.addresses.accept[0]!
    expect(kind.fromScan(`ripple:${address}?dt=77&amount=5`)).toEqual({ address, memo: '77' })
    expect(kind.fromScan(address)).toEqual({ address })
    expect(kind.fromScan(vectors.addresses.accept[4]!.input)).toEqual({ address, memo: '4294967295' })
    expect(otherKind(networkById('bitcoin')!, address)?.name).toBe('XRP Ledger')
  })
  it('payments', async () => {
    const seed = mnemonicToSeedSync(vectors.wallet)
    const [owner, second] = SIGNERS.xrp.addresses(seed, 2) as [string, string]
    for (const v of vectors.transactions) {
      const payment = { account: owner, to: v.to, amount: BigInt(v.amount), fee: BigInt(v.fee), sequence: v.sequence, last: v.last, ...(v.tag === null ? {} : { tag: v.tag }) }
      expect(encodePayment(payment), v.name).toBe(v.unsigned)
      expect(decodePayment(v.unsigned)).toEqual(payment)
      expect(kind.read(v.unsigned, owner)).toEqual({ to: v.to, asset: 'native', amount: BigInt(v.amount), ...(v.tag === null ? {} : { memo: String(v.tag) }) })
      const signed = await SIGNERS.xrp.sign(seed, 0, v.unsigned)
      expect(signed, v.name).toBe(v.signed)
      expect(await kind.verify(v.unsigned, signed, owner)).toBe(v.hash)
      await expect(SIGNERS.xrp.sign(seed, 1, v.unsigned)).rejects.toThrow('Another account')
      await expect(SIGNERS['xrp-testnet'].sign(seed, 0, v.unsigned)).rejects.toThrow('Another account')
      expect(() => kind.read(v.unsigned, second)).toThrow('Another account')
    }
    for (const v of vectors.refused) expect(() => decodePayment(v.unsigned), v.name).toThrow()
  })
  it('notices every changed byte', () => {
    const [v, other] = [vectors.transactions[1]!, vectors.transactions[0]!]
    for (let i = 0; i < v.signed.length; i += 2) {
      const changed = `${v.signed.slice(0, i)}${(Number.parseInt(v.signed.slice(i, i + 2), 16) ^ 1).toString(16).padStart(2, '0').toUpperCase()}${v.signed.slice(i + 2)}`
      expect(() => verifySigned(v.unsigned, changed), `byte ${i / 2}`).toThrow()
    }
    expect(() => verifySigned(v.unsigned, other.signed)).toThrow('differs')
    for (let i = 2; i < v.unsigned.length; i++) for (const cut of [v.unsigned.slice(0, i), `${v.unsigned}00`]) expect(() => decodePayment(cut)).toThrow()
  })
})

// --- a ledger that checks every payment, or the real program when it is installed ---

const program = process.env.KUNCIRA_XRPLD
let real: RealLedger | undefined
beforeAll(async () => { if (program) real = await RealLedger.start(program, 18702) }, 60_000)
afterAll(async () => { await real?.stop() })
afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks() })

type Change = (method: string, body: string, host: string, params: Record<string, unknown>) => string | Error | undefined
const realFetch = globalThis.fetch
let worlds = 0
async function world(change: Change = () => undefined) {
  const small = new XrpLedger()
  const ledger: Ledger = real ?? small
  const id = ++worlds
  vi.stubGlobal('fetch', vi.fn(async (input: string, init: RequestInit) => {
    if (input.startsWith('http://127.0.0.1')) return realFetch(input, init)
    const [url, body] = [new URL(input), String(init.body)]
    const { method, params } = JSON.parse(body) as { method: string; params: Record<string, unknown>[] }
    // A payment that a test answers itself never reaches the ledger.
    const kept = method === 'submit' ? change(method, '', url.host, params[0]!) : undefined
    const found = kept === undefined ? (await answer(ledger, body)).body : ''
    const changed = kept ?? change(method, found, url.host, params[0]!)
    if (changed instanceof Error) throw changed
    return new Response(changed ?? found)
  }))
  const chain = await kind.open({ ...network, id: `xrp-${id}`, rpc: ['https://a.example', 'https://b.example'] })
  const seed = mnemonicToSeedSync(newMnemonic(12))
  const [mine, other] = SIGNERS.xrp.addresses(seed, 2) as [string, string]
  const native = async () => (await chain.holdings(mine, []))[0]!
  const prepare = async (part: Partial<TransferRequest> = {}) => { const h = await native(); return chain.prepare({ from: mine, to: other, holding: h, native: h, amount: 20n * XRP, ...part }) }
  const problem = (part: Partial<TransferRequest> = {}) => prepare(part).then((p) => p.notes?.join() || 'none', (e) => [e.problem, e.least].filter(Boolean).join() || e.message)
  const send = async (prepared: Awaited<ReturnType<typeof prepare>>) => {
    const signed = await SIGNERS.xrp.sign(seed, 0, prepared.unsigned)
    const hash = await kind.verify(prepared.unsigned, signed, mine)
    await chain.broadcast(signed)
    return { hash, signed, expires: prepared.expires!, time: Date.now() }
  }
  return { small, ledger, chain, mine, other, native, prepare, problem, send }
}

describe('transfers', () => {
  it('opens an account, follows payments and keeps what the network keeps', async () => {
    const w = await world()
    expect(await w.native()).toMatchObject({ balance: 0n, locked: w.ledger.base })
    expect(await w.chain.history!(w.mine, [])).toEqual({ items: [], hidden: 0 })
    await w.ledger.fund(w.mine, 100n * XRP)
    await w.ledger.fund(w.mine, 9999n, 5) // advertising
    expect((await w.native()).balance).toBe(100n * XRP + 9999n)
    const first = await w.prepare({ memo: '4294967295' })
    expect(first).toMatchObject({ transfer: { to: w.other, asset: 'native', amount: 20n * XRP, memo: '4294967295' }, maxFee: 15n, notes: ['new-account'] })
    const sent = await w.send(first)
    expect(await w.chain.outcome(sent)).toEqual({ status: 'pending' })
    // The next payment needs the next number, which is certain only after this one is recorded.
    expect(await w.problem({ pending: [sent.hash] })).toBe('busy')
    await w.ledger.close()
    expect(await w.chain.outcome(sent)).toEqual({ status: 'success', fee: 15n })
    expect(await w.ledger.balance(w.other)).toBe(20n * XRP)
    const all = await w.prepare({ amount: 'all', pending: [sent.hash] })
    expect([all.transfer.amount, all.notes]).toEqual([80n * XRP + 9999n - 30n - w.ledger.base, []])
    await w.send(all)
    await w.ledger.close()
    expect((await w.native()).balance).toBe(w.ledger.base)
    const { items, hidden } = await w.chain.history!(w.mine, [])
    expect(hidden).toBe(1)
    expect(items.map((i) => [i.direction, i.amount, i.fee ?? null, i.memo ?? null, i.status])).toEqual([['out', String(all.transfer.amount), '15', null, 'success'], ['out', '20000000', '15', '4294967295', 'success'], ['in', '100000000', null, null, 'success']])
    expect(Math.abs(items[0]!.time - Date.now())).toBeLessThan(3_600_000) // a private ledger runs ahead of the clock
  }, 30_000)
  it('explains why a transfer cannot work', async () => {
    const w = await world()
    expect(await w.problem()).toBe('balance')
    await w.ledger.fund(w.mine, 60n * XRP)
    const { base } = w.ledger
    expect(await w.problem({ amount: 0n })).toBe('amount')
    expect(await w.problem({ amount: 61n * XRP })).toBe('balance')
    expect(await w.problem({ to: w.mine })).toBe('self')
    expect(await w.problem({ amount: 60n * XRP - base })).toBe(`reserve,${base}`)
    expect(await w.problem({ amount: 60n * XRP - base - 15n })).toBe('new-account')
    expect(await w.problem({ amount: base - 1n })).toBe(`min-new,${base}`)
    const exchange = await w.ledger.exchange()
    expect(await w.problem({ to: exchange })).toBe('tag')
    expect(await w.problem({ to: exchange, memo: '0' })).toBe('none')
    await expect(w.prepare({ memo: '4294967296' })).rejects.toThrow('destination tag')
    await expect(w.prepare({ memo: 'x' })).rejects.toThrow('destination tag')
  }, 30_000)
  it('believes the lowest numbers, so that a payment works only once', async () => {
    let lie = false
    const w = await world((method, body, host) => {
      if (!lie || host !== 'a.example') return undefined
      if (method === 'account_info') return body.replace(/"Sequence":(\d+)/, (_, n) => `"Sequence":${Number(n) + 1}`)
      return method === 'server_state' ? body.replace(/"seq":(\d+)/, (_, n) => `"seq":${Number(n) + 1_000_000}`) : undefined
    })
    await w.ledger.fund(w.mine, 60n * XRP)
    const honest = decodePayment((await w.prepare()).unsigned)
    lie = true
    expect(decodePayment((await w.prepare()).unsigned)).toEqual(honest)
  })
  it('refuses what a dishonest server says', async () => {
    let part: Change = () => undefined
    const w = await world((...p) => part(...p))
    await w.ledger.fund(w.mine, 60n * XRP)
    part = (method, body) => (method === 'fee' ? body.replace(/"open_ledger_fee":"\d+"/, '"open_ledger_fee":"900000"') : undefined)
    expect(await w.problem()).toBe('busy')
    part = (method, body) => (method === 'account_info' ? body.replaceAll(w.mine, w.other) : undefined)
    await expect(w.native()).rejects.toThrow('another account')
    part = (method) => (method === 'account_info' ? '{"result":{"status":"error","error":"slowDown"}}' : undefined)
    await expect(w.native()).rejects.toThrow('slowDown')
    part = (method) => (method === 'account_info' ? '{"result":{"status":"success","account_data":{"Account":"x"}}}' : undefined)
    await expect(w.native()).rejects.toThrow()
    // Servers that cannot try a payment are skipped.
    part = (method) => (method === 'simulate' ? '{"result":{"status":"error","error":"unknownCmd"}}' : undefined)
    expect(await w.problem()).toBe('new-account')
    part = (method) => (method === 'simulate' ? '{"result":{"status":"success","engine_result":"tecNO_PERMISSION"}}' : undefined)
    expect(await w.problem()).toBe('refusal')
    await expect(world((method) => (method === 'server_state' ? '{"result":{"status":"success","state":{"network_id":1}}}' : undefined))).rejects.toThrow('Not XRP Ledger')
  })
  it('knows the main network, also when a server does not name it', async () => {
    const state = (seq: number, id = '') => (method: string) => (method === 'server_state' ? `{"result":{"status":"success","state":{${id}"validated_ledger":{"seq":${seq},"reserve_base":1000000,"reserve_inc":200000}}}}` : undefined)
    await world(state(109_000_000))
    await expect(world(state(725_000))).rejects.toThrow('Not XRP Ledger')
    await expect(world(state(109_000_000, '"network_id":1,'))).rejects.toThrow('Not XRP Ledger')
  })
  it('knows a refusal from a lost connection', async () => {
    let part: Change = () => undefined
    const w = await world((...p) => part(...p))
    await w.ledger.fund(w.mine, 60n * XRP)
    const prepared = await w.prepare()
    const code = (name: string) => JSON.stringify({ result: { status: 'success', engine_result: name } })
    const try_ = (first: string | Error, second: string | Error) => { part = (method, _, host) => (method !== 'submit' ? undefined : host === 'a.example' ? first : second); return w.send(prepared).then(() => 'sent', (e) => (e instanceof Refused ? 'refused' : 'unsure')) }
    expect(await try_(code('temBAD_FEE'), code('telINSUF_FEE_P'))).toBe('refused')
    expect(await try_(code('tecUNFUNDED_PAYMENT'), new Error('gone'))).toBe('unsure')
    expect(await try_(code('terPRE_SEQ'), code('tefPAST_SEQ'))).toBe('unsure')
    expect(await try_(new Error('gone'), code('terQUEUED'))).toBe('sent')
    expect(await try_(code('tefPAST_SEQ'), code('tefPAST_SEQ'))).toBe('refused')
    part = () => undefined
    const sent = await w.send(prepared)
    await w.send(prepared) // sending the same payment twice does no harm
    await w.ledger.close()
    expect((await w.chain.outcome(sent)).status).toBe('success')
    expect(await w.ledger.balance(w.other)).toBe(20n * XRP)
  })
  it('gives up on a payment only after every ledger that could take it', async () => {
    let part: Change = () => undefined
    const w = await world((...p) => part(...p))
    await w.ledger.fund(w.mine, 60n * XRP)
    const prepared = await w.prepare()
    const lost = { hash: 'AB'.repeat(32), time: Date.now(), expires: prepared.expires! }
    await w.ledger.close(149)
    expect(await w.chain.outcome(lost)).toEqual({ status: 'pending' })
    await w.ledger.close(2)
    part = (method, _, host) => (method === 'tx' && host === 'b.example' ? new Error('gone') : undefined)
    expect(await w.chain.outcome(lost)).toEqual({ status: 'pending' })
    // A server that misses some of these ledgers cannot know.
    part = (method, body) => (method === 'server_state' ? body.replace(/"complete_ledgers":"[^"]*"/, `"complete_ledgers":"1-${lost.expires - 80},${lost.expires - 78}-999999"`) : undefined)
    expect(await w.chain.outcome(lost)).toEqual({ status: 'pending' })
    expect([covers('5', 5, 5), covers('1-4,6-9', 6, 9), covers('empty', 1, 2), covers('1-4,6-9', 4, 6)]).toEqual([true, true, false, false])
    part = () => undefined
    expect(await w.chain.outcome(lost)).toEqual({ status: 'failed', fee: 0n })
    await expect(w.send(prepared)).rejects.toBeInstanceOf(Refused)
  }, 30_000)
})
