import { mnemonicToSeedSync } from '@scure/bip39'
import { describe, expect, it, vi } from 'vitest'
import { forgetAccounts, KINDS, otherKind } from '../src/lib/chain'
import { addressAt, BITCOIN, scriptAt, TESTNET } from '../src/lib/chain/bitcoin/coin'
import { parse, type Plan, readPlan, signPlan, verifySigned, writePlan } from '../src/lib/chain/bitcoin/plan'
import { select } from '../src/lib/chain/bitcoin/select'
import { networkById, type Family } from '../src/lib/chain/networks'
import { Refused, type TransferRequest } from '../src/lib/chain/types'
import { SIGNERS } from '../src/lib/vault/signers'
import vectors from '../../shared/test-vectors/bitcoin.json'
import { type Change, worldsOf } from './bitcoin-world'

const network = networkById('bitcoin')!
const kind = KINDS.bitcoin
const owner = SIGNERS.bitcoin.addresses(mnemonicToSeedSync(vectors.wallet), 1)[0]!

describe('shared vectors', () => {
  it('accounts', () => {
    for (const v of vectors.accounts) {
      const [family, coin] = [v.family as Family, v.family === 'bitcoin' ? BITCOIN : TESTNET]
      const owners = SIGNERS[family].addresses(mnemonicToSeedSync(v.mnemonic), 10)
      for (const a of v.accounts) {
        expect(owners[a.index]).toBe(a.publicKey)
        for (const r of a.receive) { expect(KINDS[family].receive!(a.publicKey, r.index)).toBe(r.address); expect(KINDS[family].check(r.address).address).toBe(r.address) }
        for (const c of a.change) expect(addressAt(coin, a.publicKey, 1, c.index)).toBe(c.address)
        expect(KINDS[family].owns!(a.publicKey, a.change[1]!.address, 2)).toBe(true)
        expect(KINDS[family].owns!(a.publicKey, a.receive[3]!.address, 25)).toBe(false)
        expect(KINDS[family].owns!(a.publicKey, a.receive[3]!.address, 26)).toBe(true)
      }
    }
  })
  it('addresses', () => {
    for (const v of vectors.addresses.accept) expect(kind.check(` ${v.input}\n`).address, v.input).toBe(v.address)
    for (const v of vectors.addresses.reject) expect(kind.check(v.input).problem, v.input).toBe(v.reason)
    const { address } = vectors.addresses.accept[0]!
    expect(kind.fromScan(`bitcoin:${address}?amount=0.1&label=x`).address).toBe(address)
    expect(kind.fromScan(`BITCOIN:${address.toUpperCase()}?AMOUNT=0.1`).address).toBe(address)
    expect(otherKind(network, 'mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn')?.name).toBe('Bitcoin Testnet')
    expect(otherKind(network, 'TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t')?.name).toBe('TRON')
  })
  it('coin selection', () => {
    for (const v of vectors.selections) {
      const made = select(BITCOIN, v.values.map((n) => ({ value: BigInt(n) })), v.target === 'all' ? 'all' : BigInt(v.target), new Uint8Array(v.script), BigInt(v.rate))
      expect(made && { inputs: made.inputs.map((i) => Number(i.value)), amount: Number(made.amount), fee: Number(made.fee), change: Number(made.change) }, v.name).toEqual(v.result)
    }
  })
  it('transactions', async () => {
    const seed = mnemonicToSeedSync(vectors.wallet)
    for (const v of vectors.plans) {
      const raw = parse((JSON.parse(v.unsigned) as Plan).tx)
      const inputs = v.inputs.map((i) => ({ ...i, path: i.path as [0 | 1, number] }))
      expect(writePlan({ inputs, outputs: raw.outputs.map((o) => ({ script: o.script, value: o.amount })), change: v.change as Plan['change'] }), v.name).toBe(v.unsigned)
      const read = readPlan(BITCOIN, owner, v.unsigned)
      expect([read.to, String(read.amount), String(read.fee)]).toEqual([v.to, v.amount, v.fee])
      const signed = await SIGNERS.bitcoin.sign(seed, 0, v.unsigned)
      expect(signed).toBe(v.signed)
      expect(verifySigned(BITCOIN, owner, v.unsigned, signed)).toBe(v.hash)
      await expect(SIGNERS.bitcoin.sign(seed, 1, v.unsigned)).rejects.toThrow('Another account')
      await expect(SIGNERS['bitcoin-testnet'].sign(seed, 0, v.unsigned)).rejects.toThrow('Another account')
    }
  })
  it('refuses a plan that hides something', () => {
    const [v, first] = [vectors.plans[0]!, vectors.plans[1]!]
    const plan = JSON.parse(v.unsigned) as Plan
    const read = (change: Partial<Plan>) => () => readPlan(BITCOIN, owner, JSON.stringify({ ...plan, ...change }))
    const input = plan.inputs[0]!
    // The amount of the coin is raised, which would hide a high fee.
    const at = input.from.indexOf('a086010000000000')
    expect(at).toBeGreaterThan(0)
    expect(read({ inputs: [{ ...input, from: `${input.from.slice(0, at)}b086010000000000${input.from.slice(at + 16)}` }] })).toThrow('does not match')
    expect(read({ inputs: [{ ...input, from: (JSON.parse(first.unsigned) as Plan).inputs[0]!.from }] })).toThrow('does not match')
    expect(read({ inputs: [{ ...input, path: [0, 1] }] })).toThrow('Another account')
    expect(read({ change: [0, 0] })).toThrow('another account')
    expect(read({ change: [1, 1] })).toThrow('another account')
    expect(read({ change: null })).toThrow('Unsupported')
    expect(read({ inputs: [] })).toThrow('Unsupported')
    expect(read({ inputs: [input, input] })).toThrow('Unsupported')
    // A lock time would let a server keep the transaction and pass it on much later.
    expect(read({ tx: `${plan.tx.slice(0, -8)}40420f00` })).toThrow('Unsupported')
    expect(() => readPlan(BITCOIN, owner, v.unsigned.replace('"change"', '"extra":1,"change"'))).toThrow('Unsupported')
    expect(() => readPlan(BITCOIN, owner, ` ${v.unsigned}`)).toThrow('Unsupported')
    expect(() => verifySigned(BITCOIN, owner, v.unsigned, first.signed)).toThrow('differs')
    const wrong = signPlan(BITCOIN, readPlan(BITCOIN, owner, v.unsigned), () => new Uint8Array(32).fill(1))
    expect(() => verifySigned(BITCOIN, owner, v.unsigned, wrong)).toThrow('wrong account')
  })
})

// --- a node that checks every transaction, and Bitcoin Core when it is installed ---

const { world, tick } = worldsOf('bitcoin', process.env.KUNCIRA_BITCOIN_CORE)

describe('an account', () => {
  it('collects coins from many addresses, and moves on to a new one', async () => {
    const w = world()
    expect([await w.balance(), w.chain.next!(w.mine)]).toEqual([0n, 0])
    await w.node.fund(w.at(0), 100_000n)
    await w.node.fund(w.at(19), 20_000n) // the last one that a new wallet looks at
    await w.node.fund(w.at(39), 3000n) // found only because address 19 was used
    await w.node.fund(w.at(60), 1_000_000n) // too far away
    forgetAccounts()
    expect([await w.balance(), w.chain.next!(w.mine)]).toEqual([123_000n, 40])
    await w.node.fund(w.at(59), 7000n)
    tick(5000)
    expect([await w.balance(), w.chain.next!(w.mine)]).toEqual([1_130_000n, 61])
    vi.restoreAllMocks()
  })
  it('reads the same from servers that answer for one address at a time, and page by page', async () => {
    const w = world((path, a, host) => (host === 'b.example' && path === '/addresses/txs' ? { status: 404, body: '' } : a))
    w.node.page = 3
    for (let i = 0; i < 32; i++) await w.node.fund(w.at(i < 28 ? 0 : i - 27), 1000n + BigInt(i))
    const sum = Array.from({ length: 32 }, (_, i) => 1000n + BigInt(i)).reduce((a, b) => a + b)
    expect(await w.balance()).toBe(sum)
    forgetAccounts()
    const v = world((path, a, host) => (path === '/addresses/txs' ? { status: 404, body: '' } : host === 'a.example' && path.startsWith('/address/') ? new Error('down') : a))
    v.node.kept = w.node.kept
    const [holding] = await v.chain.holdings(w.mine, [])
    expect(holding!.balance).toBe(sum)
  })
  it('never shows a balance that was not read', async () => {
    const broken = [(path: string) => path === '/addresses/txs', (path: string) => path === '/block-height/0']
    for (const part of broken) await expect(world((path, a) => (part(path) ? { status: 429, body: '[]' } : a)).balance()).rejects.toThrow()
    await expect(world((path, a) => (path === '/block-height/0' ? { status: 200, body: 'f'.repeat(64) } : a)).balance()).rejects.toThrow('Not Bitcoin')
    const endless = world((path, a) => (path === '/addresses/txs' ? { status: 200, body: JSON.stringify([{ txid: 'ab'.repeat(32), vin: [], vout: [], fee: 0, status: { confirmed: true } }]) } : a))
    await expect(endless.balance()).rejects.toThrow('repeats')
  })
})

describe('transfers', () => {
  it('spends coins of several addresses and keeps the change', async () => {
    const w = world()
    await w.node.fund(w.at(0), 30_000n)
    await w.node.fund(w.at(1), 40_000n)
    const first = await w.prepare({ amount: 60_000n })
    expect(first.transfer).toEqual({ to: w.at(0, w.other), asset: 'native', amount: 60_000n })
    // Two inputs and two outputs have a weight of 834, and four units cost 4.018 satoshi for the next six blocks.
    expect(first.maxFee).toBe(838n)
    expect(kind.read(first.unsigned, w.mine)).toEqual(first.transfer)
    const { hash } = await w.send(first)
    expect(await w.chain.outcome({ hash, time: Date.now() })).toEqual({ status: 'pending' })
    tick(5000)
    // The own change counts at once, and can be spent before a block has it.
    expect(await w.balance()).toBe(70_000n - 60_000n - 838n)
    const second = await w.prepare({ amount: 'all', speed: 'slow' })
    expect(second.transfer.amount + second.maxFee).toBe(9162n)
    await w.send(second)
    await w.node.mine()
    expect(await w.chain.outcome({ hash, time: Date.now() })).toEqual({ status: 'success', fee: 838n })
    tick(60_000)
    expect(await w.balance()).toBe(0n)
    const { items } = await w.chain.history!(w.mine, [])
    expect(items.map((i) => [i.direction, i.amount, i.status, i.fee ?? null, i.other === w.at(0, w.other)])).toEqual([
      ['out', String(second.transfer.amount), 'success', String(second.maxFee), true], ['out', '60000', 'success', '838', true], ['in', '40000', 'success', null, false], ['in', '30000', 'success', null, false],
    ])
    vi.restoreAllMocks()
  })
  it('pays every kind of address', async () => {
    const w = world()
    for (const [i, { address }] of vectors.addresses.accept.slice(0, 5).entries()) {
      await w.node.fund(w.at(i), 100_000n)
      tick((i + 1) * 10_000)
      const p = await w.prepare({ to: address, amount: 20_000n, speed: 'fast' })
      await w.send(p)
      expect(w.node.balance(address)).toBe(20_000n)
    }
    vi.restoreAllMocks()
  })
  it('explains why a transfer cannot work', async () => {
    const w = world()
    const problem = (change: Partial<TransferRequest>) => w.prepare(change).then(() => 'none', (e) => [e.problem, e.least].filter(Boolean).join() || e.message)
    expect(await problem({})).toBe('balance')
    await w.node.fund(w.at(0), 60_000n, false)
    tick(10_000)
    expect(await problem({})).toBe('waiting') // from someone who could still take it back
    await w.node.mine()
    tick(20_000)
    expect(await problem({})).toBe('none')
    expect(await problem({ amount: 0n })).toBe('amount')
    expect(await problem({ amount: 60_001n })).toBe('balance')
    expect(await problem({ amount: 60_000n })).toBe('gas')
    expect(await problem({ amount: 293n })).toBe('min-send,294')
    await w.node.fund(w.at(1), 5000n, false)
    tick(30_000)
    expect((await w.prepare({ amount: 'all' })).notes).toEqual(['waiting'])
    vi.restoreAllMocks()
  })
  it('lets new coins of a miner rest', async () => {
    const w = world()
    await w.node.fund(w.at(0), 90_000n, true, 'miner')
    const problem = () => w.prepare().then(() => 'none', (e) => e.problem ?? e.message)
    await w.node.mine(98)
    expect([await w.balance(), await problem()]).toEqual([90_000n, 'waiting'])
    await w.node.mine()
    tick(10_000)
    expect(await problem()).toBe('none')
  })
  it('does not spend the same coin twice when a server falls behind', async () => {
    let behind = false
    const w = world((path, a, host) => {
      if (!behind || host !== 'a.example' || path !== '/addresses/txs') return a
      return { status: 200, body: JSON.stringify((JSON.parse(a.body) as { status: { confirmed: boolean } }[]).filter((t) => t.status.confirmed)) }
    })
    await w.node.fund(w.at(0), 100_000n)
    await w.node.fund(w.at(1), 90_000n)
    const { hash } = await w.send(await w.prepare({ amount: 80_000n }))
    behind = true
    forgetAccounts()
    const next = await w.prepare({ amount: 80_000n, pending: [hash] })
    await w.send(next) // a real node would refuse it, or replace the first payment
    expect(w.node.balance(w.at(0, w.other))).toBe(160_000n)
  })
  it('refuses what a dishonest server says', async () => {
    const w = world()
    const id = await w.node.fund(w.at(0), 100_000n)
    const cheat = (part: Change) => { const c = world(part); c.node.kept = w.node.kept; return c.chain.holdings(w.mine, []).then(([h]) => c.chain.prepare({ from: w.mine, to: w.at(0, w.other), holding: h!, native: h!, amount: 50_000n })) }
    await expect(cheat((path, a) => (path === `/tx/${id}/hex` ? { ...a, body: a.body.replace('a086010000000000', 'b086010000000000') } : a))).rejects.toThrow('changed a transaction')
    // The coin is said to be smaller than it is, so that the rest would go to the miners.
    forgetAccounts()
    await expect(cheat((path, a) => (path === '/addresses/txs' ? { ...a, body: a.body.replace('"value":100000', '"value":60000') } : a))).rejects.toThrow('does not match the request')
    forgetAccounts()
    await expect(cheat((path, a) => (path === '/fee-estimates' ? { ...a, body: '{"6":90000}' } : a))).rejects.toThrow('fee could not be read')
  })
  it('knows a refusal from a lost connection', async () => {
    let part: Change = (_, a) => a
    const w = world((p, a, h) => part(p, a, h))
    await w.node.fund(w.at(0), 100_000n)
    const prepared = await w.prepare()
    part = (path, a) => (path === '/tx' ? new Error('gone') : a)
    await expect(w.send(prepared)).rejects.not.toBeInstanceOf(Refused)
    // It had arrived all the same, so sending it again is no refusal either.
    part = (_, a) => a
    const { hash } = await w.send(prepared)
    part = (path, a) => (path === '/tx' ? { status: 400, body: 'sendrawtransaction RPC error -26: dust' } : a)
    await expect(w.send(prepared)).rejects.toBeInstanceOf(Refused)
    part = (path, a, host) => (path === '/tx' ? (host === 'a.example' ? { status: 400, body: 'sendrawtransaction RPC error -26: dust' } : { status: 503, body: '' }) : a)
    await expect(w.send(prepared)).rejects.not.toBeInstanceOf(Refused)
    // A transaction that every server forgot counts as failed only when no node would still pass it on.
    w.node.kept.delete(hash)
    part = (_, a) => a
    expect(await w.chain.outcome({ hash, time: Date.now() - 13 * 86_400_000 })).toEqual({ status: 'pending' })
    expect(await w.chain.outcome({ hash, time: Date.now() - 15 * 86_400_000 })).toEqual({ status: 'failed', fee: 0n })
    part = (path, a, host) => (host === 'b.example' && path === `/tx/${hash}` ? { status: 429, body: '' } : a)
    expect(await w.chain.outcome({ hash, time: Date.now() - 15 * 86_400_000 })).toEqual({ status: 'pending' })
  })
  it('hides coins that are only sent to follow an account', async () => {
    const w = world()
    await w.node.fund(w.at(0), 546n)
    await w.node.fund(w.at(0), 30_000n)
    const page = await w.chain.history!(w.mine, [])
    expect([page.items.length, page.hidden]).toEqual([1, 1])
    const all = await w.prepare({ amount: 'all' })
    expect(all.transfer.amount + all.maxFee).toBe(30_000n)
    expect(scriptAt(BITCOIN, w.mine, 0, 0)).toHaveLength(22)
  })
})
