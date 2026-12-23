import { mnemonicToSeedSync } from '@scure/bip39'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { Core } from '../e2e/bitcoin'
import { DogecoinNode } from '../e2e/dogecoin'
import { KINDS, otherKind } from '../src/lib/chain'
import { DOGECOIN } from '../src/lib/chain/bitcoin/coin'
import { parse, type Plan, readPlan, signPlan, verifySigned, writePlan } from '../src/lib/chain/bitcoin/plan'
import { select } from '../src/lib/chain/bitcoin/select'
import { type Family, networkById } from '../src/lib/chain/networks'
import { Refused, type TransferRequest } from '../src/lib/chain/types'
import { newMnemonic } from '../src/lib/vault/entropy'
import { SIGNERS } from '../src/lib/vault/signers'
import vectors from '../../shared/test-vectors/dogecoin.json'

const network = networkById('dogecoin')!
const kind = KINDS.dogecoin
const DOGE = 100_000_000n

describe('shared vectors', () => {
  it('accounts and addresses', () => {
    for (const v of vectors.accounts) {
      const owners = SIGNERS[v.family as Family].addresses(mnemonicToSeedSync(v.mnemonic), 10)
      for (const a of v.accounts) { expect(owners[a.index]).toBe(a.address); expect(KINDS[v.family as Family].check(a.address).address).toBe(a.address) }
    }
    for (const v of vectors.addresses.accept) expect(kind.check(` ${v.input}\n`).address, v.input).toBe(v.address)
    for (const v of vectors.addresses.reject) expect(kind.check(v.input).problem, v.input).toBe(v.reason)
    expect(kind.fromScan(`dogecoin:${vectors.addresses.accept[0]!.address}?amount=10`).address).toBe(vectors.addresses.accept[0]!.address)
    expect(otherKind(networkById('bitcoin')!, vectors.addresses.accept[0]!.address)?.name).toBe('Dogecoin')
    expect(otherKind(network, vectors.accounts[1]!.accounts[0]!.address)?.name).toBe('Dogecoin Testnet')
  })
  it('coin selection and transactions', async () => {
    for (const v of vectors.selections) {
      const made = select(DOGECOIN, v.values.map((n) => ({ value: BigInt(n) })), v.target === 'all' ? 'all' : BigInt(v.target), new Uint8Array(v.script), BigInt(v.rate))
      expect(made && { inputs: made.inputs.map((i) => Number(i.value)), amount: Number(made.amount), fee: Number(made.fee), change: Number(made.change) }, v.name).toEqual(v.result)
    }
    const seed = mnemonicToSeedSync(vectors.wallet)
    const [owner, second] = SIGNERS.dogecoin.addresses(seed, 2) as [string, string]
    for (const v of vectors.plans) {
      const raw = parse((JSON.parse(v.unsigned) as Plan).tx)
      const inputs = v.inputs.map((i) => ({ ...i, path: i.path as [0, number] }))
      expect(writePlan({ inputs, outputs: raw.outputs.map((o) => ({ script: o.script, value: o.amount })), change: v.change as Plan['change'] }), v.name).toBe(v.unsigned)
      const read = readPlan(DOGECOIN, owner, v.unsigned)
      expect([read.to, String(read.amount), String(read.fee)]).toEqual([v.to, v.amount, v.fee])
      const signed = await SIGNERS.dogecoin.sign(seed, 0, v.unsigned)
      expect(signed, v.name).toBe(v.signed)
      expect(verifySigned(DOGECOIN, owner, v.unsigned, signed)).toBe(v.hash)
      await expect(SIGNERS.dogecoin.sign(seed, 1, v.unsigned)).rejects.toThrow('Another account')
      expect(() => verifySigned(DOGECOIN, second, v.unsigned, signed)).toThrow('Another account')
      expect(() => verifySigned(DOGECOIN, owner, v.unsigned, signPlan(DOGECOIN, readPlan(DOGECOIN, owner, v.unsigned), () => new Uint8Array(32).fill(1)))).toThrow('wrong account')
    }
    expect(() => verifySigned(DOGECOIN, owner, vectors.plans[0]!.unsigned, vectors.plans[1]!.signed)).toThrow('differs')
  })
  it('refuses a plan that hides something', () => {
    const owner = vectors.accounts.find((a) => a.mnemonic === vectors.wallet && a.family === 'dogecoin')!.accounts[0]!.address
    const v = vectors.plans[0]!
    const plan = JSON.parse(v.unsigned) as Plan
    const read = (change: Partial<Plan>) => () => readPlan(DOGECOIN, owner, JSON.stringify({ ...plan, ...change }))
    const input = plan.inputs[0]!
    expect(input.from).toContain('0065cd1d00000000')
    // The coin is said to be larger. Signatures of this kind do not cover it, so this would hide a high fee.
    expect(read({ inputs: [{ ...input, from: input.from.replace('0065cd1d00000000', '0065cd1e00000000') }] })).toThrow('does not match')
    expect(read({ inputs: [{ ...input, path: [0, 1] }] })).toThrow('Another account')
    expect(read({ inputs: [{ ...input, path: [1, 0] }] })).toThrow('Another account')
    expect(read({ change: [0, 0] })).toThrow('another account')
    expect(read({ change: [1, 1] })).toThrow('Another account')
    expect(read({ change: null })).toThrow('Unsupported')
  })
})

// --- a node that checks every transaction, and Dogecoin Core when it is installed ---

const program = process.env.KUNCIRA_DOGECOIN_CORE
let core: Core | undefined
beforeAll(async () => { if (program) core = await Core.start(program, 18604) }, 60_000)
afterAll(async () => { await core?.stop() })
afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks() })

type Change = (url: URL, answer: { status: number; body: string }, post: string) => { status: number; body: string } | Error
const realFetch = globalThis.fetch
/** A new wallet, and the free servers of the network, or one of the user's own. */
async function world(change: Change = (_, a) => a, own?: string) {
  const node = new DogecoinNode('dogecoin', core)
  const asked: string[] = []
  vi.stubGlobal('fetch', vi.fn(async (input: string, init: RequestInit) => {
    if (input.startsWith('http://127.0.0.1')) return realFetch(input, init)
    const [url, post] = [new URL(input), init.body as string | undefined]
    asked.push(`${url.host}${url.pathname}`)
    const answer = change(url, await node.at(url, post), post ?? '')
    if (answer instanceof Error) throw answer
    return new Response(answer.body, { status: answer.status })
  }))
  const chain = await kind.open(network, own)
  const seed = mnemonicToSeedSync(newMnemonic(12))
  const [mine, other] = SIGNERS.dogecoin.addresses(seed, 2) as [string, string]
  const balance = async () => (await chain.holdings(mine, []))[0]!.balance
  const prepare = async (part: Partial<TransferRequest> = {}) => { const [native] = await chain.holdings(mine, []); return chain.prepare({ from: mine, to: other, holding: native!, native: native!, amount: 50n * DOGE, ...part }) }
  const send = async (prepared: Awaited<ReturnType<typeof prepare>>) => {
    const signed = await SIGNERS.dogecoin.sign(seed, 0, prepared.unsigned)
    const hash = await kind.verify(prepared.unsigned, signed, mine)
    await chain.broadcast(signed)
    return { hash, signed }
  }
  return { node, chain, asked, mine, other, balance, prepare, send }
}
const down = (...hosts: string[]): Change => (url, a) => (hosts.includes(url.hostname) ? new Error('down') : a)

describe('transfers', () => {
  it.each([['the free servers', down(), undefined], ['BlockCypher alone', down('sochain.com', 'dogecoin.drpc.org'), undefined], ['an own server', down(), 'https://doge.example/api/v2']])('reads, sends and follows with %s', async (_, change, own) => {
    const w = await world(change, own)
    expect(await w.balance()).toBe(0n)
    for (let i = 0; i < 12; i++) await w.node.fund(w.mine, BigInt(10 + i) * DOGE)
    await w.node.fund(w.mine, 9_999_999n) // sent only to follow the account
    expect(await w.balance()).toBe(186n * DOGE + 9_999_999n)
    const first = await w.prepare({ amount: 60n * DOGE })
    expect(first.transfer).toEqual({ to: w.other, asset: 'native', amount: 60n * DOGE })
    // Three coins would be exactly enough without a fee. Four inputs and two outputs have 670 bytes, for 14,000 koinu each.
    expect(first.maxFee).toBe(BigInt(670 * 14_000))
    expect(kind.read(first.unsigned, w.mine)).toEqual(first.transfer)
    const { hash } = await w.send(first)
    expect(await w.chain.outcome({ hash, time: Date.now() })).toEqual({ status: 'pending' })
    // The own change counts at once, and can be spent before a block has it.
    expect(await w.balance()).toBe(126n * DOGE + 9_999_999n - first.maxFee)
    const second = await w.prepare({ amount: 'all', speed: 'slow', pending: [hash] })
    expect(second.transfer.amount + second.maxFee).toBe(126n * DOGE - first.maxFee)
    await w.send(second)
    await w.node.mine()
    expect(await w.chain.outcome({ hash, time: Date.now() })).toEqual({ status: 'success', fee: first.maxFee })
    expect(await w.balance()).toBe(9_999_999n)
    expect(w.node.balance(w.other)).toBe(60n * DOGE + second.transfer.amount)
    const page = await w.chain.history!(w.mine, [])
    expect([page.items.length, page.hidden]).toEqual([14, 1])
    expect(page.items.filter((i) => i.direction === 'out').map((i) => [i.amount, i.fee, i.status, i.other]).sort()).toEqual([[String(60n * DOGE), String(first.maxFee), 'success', w.other], [String(second.transfer.amount), String(second.maxFee), 'success', w.other]].sort())
    // What is stored already is not asked for again.
    const known = new Set(page.items.map((i) => i.hash))
    const before = w.asked.length
    expect((await w.chain.history!(w.mine, [], (h) => known.has(h))).items).toEqual([])
    expect(w.asked.length - before).toBeLessThanOrEqual(3)
  }, 30_000)
  it('explains why a transfer cannot work', async () => {
    const w = await world()
    const problem = (part: Partial<TransferRequest>) => w.prepare(part).then((p) => p.notes?.join() || 'none', (e) => [e.problem, e.least].filter(Boolean).join() || e.message)
    expect(await problem({})).toBe('balance')
    await w.node.fund(w.mine, 60n * DOGE, false)
    expect(await problem({})).toBe('waiting') // from someone who could still take it back
    await w.node.mine()
    expect(await problem({})).toBe('none')
    expect(await problem({ amount: 0n })).toBe('amount')
    expect(await problem({ amount: 60n * DOGE })).toBe('gas')
    expect(await problem({ amount: 999_999n })).toBe('min-send,1000000')
    await w.send(await w.prepare({ amount: 1_000_000n }))
    await w.node.mine()
    await w.node.fund(w.mine, 5n * DOGE, false)
    expect(await problem({ amount: 'all' })).toBe('waiting')
  })
  it('lets new coins of a miner rest', async () => {
    const w = await world()
    await w.node.fund(w.mine, 10_000n * DOGE, true, 'miner')
    await w.node.fund(w.mine, 70n * DOGE)
    await w.node.mine(100)
    // Only the other coin can be spent.
    expect((await w.prepare({ amount: 60n * DOGE })).transfer.amount).toBe(60n * DOGE)
    await expect(w.prepare({ amount: 100n * DOGE })).rejects.toMatchObject({ problem: 'waiting' })
    expect((await w.prepare({ amount: 'all' })).transfer.amount).toBeLessThan(70n * DOGE)
    await w.node.mine(138)
    expect((await w.prepare({ amount: 100n * DOGE })).transfer.amount).toBe(100n * DOGE)
  })
  it('does not spend the same coin twice when a server falls behind', async () => {
    let old = ''
    const w = await world((url, a) => (old && url.pathname.includes('unspent_outputs') ? { status: 200, body: old } : a))
    await w.node.fund(w.mine, 100n * DOGE)
    await w.node.fund(w.mine, 90n * DOGE)
    const before = w.node.answerSochain(`/unspent_outputs/DOGE/${w.mine}/1`).body
    const { hash } = await w.send(await w.prepare({ amount: 80n * DOGE }))
    old = before
    await w.send(await w.prepare({ amount: 80n * DOGE, pending: [hash] }))
    expect(w.node.balance(w.other)).toBe(160n * DOGE)
  })
  it('refuses what a dishonest server says', async () => {
    let part: Change = (_, a) => a
    const w = await world((...p) => part(...p))
    await w.node.fund(w.mine, 100n * DOGE)
    part = (_, a, post) => (post.includes('getrawtransaction') ? { ...a, body: a.body.replace('00e40b5402000000', '00e40b5403000000') } : a)
    // BlockCypher tells the truth, so the transfer is still possible.
    expect((await w.prepare()).transfer.amount).toBe(50n * DOGE)
    part = (_, a) => ({ ...a, body: a.body.replace('00e40b5402000000', '00e40b5403000000') })
    const v = await world((...p) => part(...p))
    await v.node.fund(v.mine, 100n * DOGE)
    await expect(v.prepare()).rejects.toThrow('changed a transaction')
    // The coin is said to be smaller than it is, so that the rest would go to the miners.
    part = (url, a) => (url.pathname.includes('unspent_outputs') ? { ...a, body: a.body.replace('"100.00000000"', '"60.00000000"') } : a)
    await expect(v.prepare()).rejects.toThrow('does not match the request')
    // An absurd fee is not believed, and the least fee counts.
    part = (_, a, post) => (post.includes('estimatesmartfee') ? { ...a, body: '{"result":{"feerate":900}}' } : a.body.includes('medium_fee_per_kb') ? { status: 429, body: '' } : a)
    expect((await v.prepare()).maxFee).toBe(BigInt(226 * 2000))
  })
  it('never shows a balance that was not read', async () => {
    await expect(world((_, a) => ({ ...a, status: 429 })).then((w) => w.balance())).rejects.toThrow('429')
    await expect(world((_, a) => ({ ...a, body: '{"status":"success","data":{}}' })).then((w) => w.balance())).rejects.toThrow()
    await expect(world((url, a) => (url.pathname.endsWith('/block-index/0') ? { status: 200, body: '{"blockHash":"00"}' } : a), 'https://other.example/api/v2')).rejects.toThrow('Not Dogecoin')
  })
  it('knows a refusal from a lost connection', async () => {
    let part: Change = (_, a) => a
    const w = await world((...p) => part(...p))
    await w.node.fund(w.mine, 100n * DOGE)
    const prepared = await w.prepare()
    const push = (url: URL, post: string) => url.pathname.endsWith('/txs/push') ? 'cypher' : post.includes('sendrawtransaction') ? 'core' : ''
    const no = { cypher: { status: 400, body: '{"error":"Error validating transaction: insufficient priority."}' }, core: { status: 200, body: '{"error":{"code":-26,"message":"66: insufficient fee"}}' } }
    part = (url, a, post) => { const at = push(url, post); return at ? no[at] : a }
    await expect(w.send(prepared)).rejects.toBeInstanceOf(Refused)
    part = (url, a, post) => { const at = push(url, post); return at === 'core' ? no.core : at ? new Error('gone') : a }
    await expect(w.send(prepared)).rejects.not.toBeInstanceOf(Refused)
    part = (url, a, post) => (push(url, post) === 'core' ? { status: 200, body: '{"error":{"code":15,"message":"You reached Public endpoint rate limit"}}' } : push(url, post) ? no.cypher : a)
    await expect(w.send(prepared)).rejects.not.toBeInstanceOf(Refused)
    part = (_, a) => a
    const { hash } = await w.send(prepared)
    await w.send(prepared) // sending the same transaction twice does no harm
    w.node.kept.delete(hash)
    expect(await w.chain.outcome({ hash, time: Date.now() - 13 * 86_400_000 })).toEqual({ status: 'pending' })
    expect(await w.chain.outcome({ hash, time: Date.now() - 15 * 86_400_000 })).toEqual({ status: 'failed', fee: 0n })
    part = (url, a, post) => (post.includes('getrawtransaction') ? { status: 429, body: '' } : a)
    expect(await w.chain.outcome({ hash, time: Date.now() - 15 * 86_400_000 })).toEqual({ status: 'pending' })
  })
})
