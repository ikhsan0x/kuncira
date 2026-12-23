import { mnemonicToSeedSync } from '@scure/bip39'
import { describe, expect, it } from 'vitest'
import { forgetAccounts, KINDS, otherKind } from '../src/lib/chain'
import { addressAt, LITECOIN } from '../src/lib/chain/bitcoin/coin'
import { idOf, parse, type Plan, readPlan, verifySigned, withoutMweb, writePlan } from '../src/lib/chain/bitcoin/plan'
import { select } from '../src/lib/chain/bitcoin/select'
import { networkById } from '../src/lib/chain/networks'
import { Refused, type TransferRequest } from '../src/lib/chain/types'
import { SIGNERS } from '../src/lib/vault/signers'
import vectors from '../../shared/test-vectors/litecoin.json'
import { type Change, worldsOf } from './bitcoin-world'

const network = networkById('litecoin')!
const kind = KINDS.litecoin
const { world, tick } = worldsOf('litecoin', process.env.KUNCIRA_LITECOIN_CORE)

describe('shared vectors', () => {
  it('accounts and addresses', () => {
    for (const v of vectors.accounts) {
      const owners = SIGNERS.litecoin.addresses(mnemonicToSeedSync(v.mnemonic), 10)
      for (const a of v.accounts) {
        expect(owners[a.index]).toBe(a.publicKey)
        for (const r of a.receive) expect(kind.receive!(a.publicKey, r.index)).toBe(r.address)
        for (const c of a.change) expect(addressAt(LITECOIN, a.publicKey, 1, c.index)).toBe(c.address)
      }
    }
    for (const v of vectors.addresses.accept) expect(kind.check(` ${v.input}\n`).address, v.input).toBe(v.address)
    for (const v of vectors.addresses.reject) expect(kind.check(v.input).problem, v.input).toBe(v.reason)
    expect(kind.fromScan(`litecoin:${vectors.addresses.accept[0]!.address}?amount=0.1`).address).toBe(vectors.addresses.accept[0]!.address)
    // An address that begins with 3 could be meant for Bitcoin, and the app says so.
    expect(otherKind(network, '3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy')?.name).toBe('Bitcoin')
    expect(otherKind(networkById('bitcoin')!, 'LM2WMpR1Rp6j3Sa59cMXMs1SPzj9eXpGc1')?.name).toBe('Litecoin')
  })
  it('coin selection and transactions', async () => {
    for (const v of vectors.selections) {
      const made = select(LITECOIN, v.values.map((n) => ({ value: BigInt(n) })), v.target === 'all' ? 'all' : BigInt(v.target), new Uint8Array(v.script), BigInt(v.rate))
      expect(made && { inputs: made.inputs.map((i) => Number(i.value)), amount: Number(made.amount), fee: Number(made.fee), change: Number(made.change) }, v.name).toEqual(v.result)
    }
    const seed = mnemonicToSeedSync(vectors.wallet)
    const owner = SIGNERS.litecoin.addresses(seed, 1)[0]!
    for (const v of vectors.plans) {
      const raw = parse((JSON.parse(v.unsigned) as Plan).tx)
      const inputs = v.inputs.map((i) => ({ ...i, path: i.path as [0 | 1, number] }))
      expect(writePlan({ inputs, outputs: raw.outputs.map((o) => ({ script: o.script, value: o.amount })), change: v.change as Plan['change'] }), v.name).toBe(v.unsigned)
      const read = readPlan(LITECOIN, owner, v.unsigned)
      expect([read.to, String(read.amount), String(read.fee)]).toEqual([v.to, v.amount, v.fee])
      const signed = await SIGNERS.litecoin.sign(seed, 0, v.unsigned)
      expect(signed).toBe(v.signed)
      expect(verifySigned(LITECOIN, owner, v.unsigned, signed)).toBe(v.hash)
      // The same phrase has other keys on Bitcoin.
      await expect(SIGNERS.bitcoin.sign(seed, 0, v.unsigned)).rejects.toThrow('Another account')
    }
  })
  it('reads payments out of the private side', () => {
    for (const v of vectors.mweb) {
      expect(() => idOf(parse(v.raw))).toThrow()
      expect(idOf(parse(withoutMweb(v.raw))), v.name).toBe(v.id)
      for (const n of [14, 20, 60]) expect(() => withoutMweb(v.raw.slice(0, n))).toThrow()
    }
    for (const v of vectors.plans) expect(withoutMweb(v.signed)).toBe(v.signed)
  })
})

describe('servers', () => {
  it('reads the same in both languages', async () => {
    const w = world()
    for (let i = 0; i < 60; i++) await w.node.fund(w.at(i < 55 ? 0 : i - 54), 10_000n + BigInt(i))
    await w.node.fund(w.at(2), 7000n, false)
    await w.node.fund(w.at(3), 2999n)
    const sum = Array.from({ length: 60 }, (_, i) => 10_000n + BigInt(i)).reduce((a, b) => a + b) + 9999n
    expect(await w.balance()).toBe(sum)
    const seen = await w.chain.history!(w.mine, [])
    expect([seen.items.length, seen.hidden, w.chain.next!(w.mine)]).toEqual([61, 1, 6])
    forgetAccounts()
    let busy = 0
    const b = world((_, a) => (busy++ % 9 === 8 ? { status: 429, body: '' } : a), ['book.example'])
    b.node.kept = w.node.kept
    b.node.height = w.node.height
    const [holding] = await b.chain.holdings(w.mine, [])
    expect(holding!.balance).toBe(sum)
    expect(b.chain.next!(w.mine)).toBe(6)
    const order = (list: typeof seen.items) => list.map((i) => `${i.hash} ${i.amount} ${i.direction} ${i.status} ${i.other}`).sort()
    expect(order((await b.chain.history!(w.mine, [])).items)).toEqual(order(seen.items))
  }, 60_000)
  it('never shows a balance that was not read', async () => {
    await expect(world((_, a) => ({ ...a, status: 503 }), ['book.example']).balance()).rejects.toThrow('503')
    await expect(world((path, a) => (path === '/block-index/0' ? { status: 200, body: '{"blockHash":"00"}' } : a), ['book.example']).balance()).rejects.toThrow('Not Litecoin')
    const w = world((path, a) => (path.startsWith('/address/') ? { ...a, body: a.body.replace(/"txs":\d+/, '"txs":4') } : a), ['book.example'])
    await w.node.fund(w.at(0), 50_000n)
    await expect(w.balance()).rejects.toThrow('left something out')
  })
})

describe('transfers', () => {
  it.each([['a.example', 'book.example'], ['book.example', 'a.example']])('sends through %s first and %s', async (...hosts) => {
    const w = world(undefined, hosts)
    w.node.fees = { 1: 3, 2: 2.75, 3: 2, 6: 1.6, 24: 0.99 }
    await w.node.fund(w.at(0), 300_000n)
    await w.node.fund(w.at(1), 400_000n)
    const first = await w.prepare({ amount: 600_000n })
    // A weight of 834, at 1.6 litoshi for four units.
    expect([first.transfer.amount, first.maxFee]).toEqual([600_000n, 334n])
    const { hash } = await w.send(first)
    expect(await w.chain.outcome({ hash, time: Date.now() })).toEqual({ status: 'pending' })
    tick(5000)
    const second = await w.prepare({ amount: 'all', speed: 'slow' })
    // The estimate is below what nodes pass on, so the least fee counts: one litoshi for each virtual byte.
    expect([second.transfer.amount + second.maxFee, second.maxFee]).toEqual([99_666n, 110n])
    await w.send(second)
    await w.node.mine()
    expect(await w.chain.outcome({ hash, time: Date.now() })).toEqual({ status: 'success', fee: 334n })
    tick(60_000)
    expect(await w.balance()).toBe(0n)
    expect((await w.chain.history!(w.mine, [])).items.map((i) => [i.direction, i.amount, i.fee ?? null])).toEqual([['out', '99556', '110'], ['out', '600000', '334'], ['in', '400000', null], ['in', '300000', null]])
  }, 30_000)
  it('pays every kind of address the least that nodes accept', async () => {
    const w = world()
    const kinds = vectors.addresses.accept.slice(0, 5).map((v) => v.address)
    for (const [i, least] of [2940n, 5460n, 5400n, 3300n, 3300n].entries()) {
      await w.node.fund(w.at(i), 100_000n)
      tick((i + 1) * 10_000)
      const to = kinds[i]!
      const problem = await w.prepare({ to, amount: least - 1n }).catch((e) => e)
      expect([problem.problem, problem.least]).toEqual(['min-send', least])
      await w.send(await w.prepare({ to, amount: least }))
      expect(w.node.balance(to)).toBe(least)
    }
  })
  it('lets coins from the private side rest before it spends them', async () => {
    const w = world(undefined, ['a.example', 'book.example'])
    await w.node.fund(w.at(0), 500_000n, true, 'private')
    const problem = (change: Partial<TransferRequest> = {}) => w.prepare(change).then((p) => p.notes?.join() || 'none', (e) => e.problem ?? e.message)
    expect(await w.balance()).toBe(500_000n)
    expect((await w.chain.history!(w.mine, [])).items.map((i) => [i.direction, i.amount])).toEqual([['in', '500000']])
    for (let blocks = 1; blocks < 6; blocks++) { tick(blocks * 10_000); expect(await problem(), `${blocks} blocks`).toBe('waiting'); await w.node.mine() }
    tick(60_000)
    await w.node.fund(w.at(1), 70_000n, false)
    expect(await problem({ amount: 'all' })).toBe('waiting')
    tick(70_000)
    const { hash } = await w.send(await w.prepare())
    await w.node.mine()
    expect((await w.chain.outcome({ hash, time: Date.now() })).status).toBe('success')
    expect(w.node.balance(w.at(0, w.other))).toBe(50_000n)
  }, 30_000)
  it('knows a refusal from a lost connection', async () => {
    let part: Change = (_, a) => a
    const w = world((p, a, h) => part(p, a, h), ['a.example', 'book.example'])
    await w.node.fund(w.at(0), 100_000n)
    const prepared = await w.prepare()
    const dust = (host: string) => ({ status: 400, body: host === 'a.example' ? 'sendrawtransaction RPC error: {"code":-26,"message":"dust"}' : '{"error":"-26: dust"}' })
    part = (path, a, host) => (path === '/tx' || path === '/sendtx/' ? dust(host) : a)
    await expect(w.send(prepared)).rejects.toBeInstanceOf(Refused)
    part = (path, a, host) => (path === '/tx' ? dust(host) : path === '/sendtx/' ? new Error('gone') : a)
    await expect(w.send(prepared)).rejects.not.toBeInstanceOf(Refused)
    part = (_, a) => a
    const { hash } = await w.send(prepared)
    w.node.kept.delete(hash)
    expect(await w.chain.outcome({ hash, time: Date.now() - 13 * 86_400_000 })).toEqual({ status: 'pending' })
    expect(await w.chain.outcome({ hash, time: Date.now() - 15 * 86_400_000 })).toEqual({ status: 'failed', fee: 0n })
  })
})
