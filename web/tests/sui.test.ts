import { base64 } from '@scure/base'
import { mnemonicToSeedSync } from '@scure/bip39'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { SUI, SuiNode } from '../e2e/sui'
import { checkContract, KINDS, otherKind } from '../src/lib/chain'
import { networkById } from '../src/lib/chain/networks'
import { decodeOrder, encodeOrder, type Order, verifySigned } from '../src/lib/chain/sui/transaction'
import { Refused, type TransferRequest } from '../src/lib/chain/types'
import { newMnemonic } from '../src/lib/vault/entropy'
import { SIGNERS } from '../src/lib/vault/signers'
import vectors from '../../shared/test-vectors/sui.json'

const network = networkById('sui')!
const kind = KINDS.sui
const chain = network.genesis!
const USDC = network.tokens[0]!.address
const COIN = 1_000_000_000n

const orderOf = (o: (typeof vectors.transactions)[number]['order']): Order => {
  const refs = (list: typeof o.gas) => list.map((r) => ({ ...r, version: BigInt(r.version) }))
  return { ...o, amount: BigInt(o.amount), held: BigInt(o.held), price: BigInt(o.price), budget: BigInt(o.budget), coins: refs(o.coins), gas: refs(o.gas) }
}

describe('shared vectors', () => {
  it('accounts and addresses', () => {
    for (const v of vectors.accounts) {
      const owners = SIGNERS.sui.addresses(mnemonicToSeedSync(v.mnemonic), 10)
      for (const a of v.accounts) expect(owners[a.index]).toBe(a.address)
      expect(SIGNERS['sui-testnet'].addresses(mnemonicToSeedSync(v.mnemonic), 1)[0]).toBe(owners[0])
    }
    for (const v of vectors.addresses.accept) expect(kind.check(` ${v.input}\n`).address, v.input).toBe(v.address)
    for (const v of vectors.addresses.reject) expect(kind.check(v.input).problem, v.input).toBe(v.reason)
    for (const v of vectors.addresses.coins) expect(checkContract(network, v.input).address, v.input).toBe(v.coin)
    for (const text of vectors.addresses.noCoins) expect(checkContract(network, text).problem, text).toBeDefined()
    const { address } = vectors.addresses.accept[0]!
    expect(kind.fromScan(`sui:${address}?amount=1`).address).toBe(address)
    expect(otherKind(networkById('ethereum')!, address)?.name).toBe('Sui')
  })
  it('transfers', async () => {
    const seed = mnemonicToSeedSync(vectors.wallet)
    const [owner, second] = SIGNERS.sui.addresses(seed, 2) as [string, string]
    for (const v of vectors.transactions) {
      const order = orderOf(v.order)
      expect(base64.encode(encodeOrder(order, chain)), v.name).toBe(v.unsigned)
      expect(decodeOrder(base64.decode(v.unsigned), chain), v.name).toEqual(order)
      expect(kind.read(v.unsigned, owner)).toEqual({ to: v.order.to, asset: v.order.coin === SUI ? 'native' : USDC, amount: order.amount })
      const signed = await SIGNERS.sui.sign(seed, 0, v.unsigned)
      expect(signed, v.name).toBe(`${v.unsigned}.${v.signature}`)
      expect(await kind.verify(v.unsigned, signed, owner)).toBe(v.id)
      await expect(SIGNERS.sui.sign(seed, 1, v.unsigned)).rejects.toThrow('Another account')
      expect(() => kind.read(v.unsigned, second)).toThrow('Another account')
    }
    for (const v of vectors.refused) expect(() => decodeOrder(base64.decode(v.unsigned), chain), v.name).toThrow()
  })
  it('notices every changed byte', { timeout: 30_000 }, () => {
    for (const [n, v] of vectors.transactions.slice(0, 8).entries()) {
      const bytes = base64.decode(v.unsigned)
      const before = JSON.stringify(decodeOrder(bytes, chain), (_, x) => (typeof x === 'bigint' ? String(x) : x))
      for (let i = 0; i < bytes.length; i++) {
        const changed = bytes.slice()
        changed[i]! ^= 1
        // Every byte is either refused, or changes what the user is shown or what the network checks.
        try { expect(JSON.stringify(decodeOrder(changed, chain), (_, x) => (typeof x === 'bigint' ? String(x) : x)), `${n} byte ${i}`).not.toBe(before) } catch (e) { if ((e as Error).name === 'AssertionError') throw e }
        expect(() => verifySigned(base64.encode(changed), chain, `${base64.encode(changed)}.${v.signature}`)).toThrow()
      }
      for (const cut of [1, 10, 50]) expect(() => decodeOrder(bytes.slice(0, -cut), chain)).toThrow()
      expect(() => decodeOrder(Uint8Array.of(...bytes, 0), chain)).toThrow()
    }
    // A transfer that the address pays by itself names its network, so it cannot be repeated on another one.
    expect(() => decodeOrder(base64.decode(vectors.transactions[1]!.unsigned), networkById('sui-testnet')!.genesis!)).toThrow()
  })
})

// --- a network that carries every transfer out with the official library ---

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks() })
type Change = (body: string, answer: string, host: string) => string | Error | undefined
let worlds = 0
async function world(change: Change = () => undefined) {
  const node = new SuiNode()
  node.tokens.set(USDC, { name: 'USDC', symbol: 'USDC', decimals: 6 })
  vi.stubGlobal('fetch', vi.fn(async (input: string, init: RequestInit) => {
    const [url, body] = [new URL(input), String(init.body)]
    // A transfer that a test answers itself never reaches the network.
    const kept = body.includes('executeTransaction') ? change(body, '', url.host) : undefined
    const found = kept === undefined ? (await node.answer(body)).body : ''
    const changed = kept ?? change(body, found, url.host)
    if (changed instanceof Error) throw changed
    return new Response(changed ?? found)
  }))
  const id = ++worlds
  const open = await kind.open({ ...network, rpc: [`https://a.example/${id}`, `https://b.example/${id}`] })
  const seed = mnemonicToSeedSync(newMnemonic(12))
  const [mine, other] = SIGNERS.sui.addresses(seed, 2) as [string, string]
  const holdings = () => open.holdings(mine, [])
  const prepare = async (part: Partial<TransferRequest> & { asset?: string } = {}) => { const all = await holdings(); return open.prepare({ from: mine, to: other, holding: all.find((h) => h.asset === (part.asset ?? 'native'))!, native: all[0]!, amount: COIN, ...part }) }
  const problem = (part: Parameters<typeof prepare>[0] = {}) => prepare(part).then((p) => p.notes?.join() || 'none', (e) => e.problem ?? e.message)
  const send = async (prepared: Awaited<ReturnType<typeof prepare>>) => {
    const signed = await SIGNERS.sui.sign(seed, 0, prepared.unsigned)
    const hash = await kind.verify(prepared.unsigned, signed, mine)
    await open.broadcast(signed)
    return { hash, signed, expires: prepared.expires!, time: Date.now() }
  }
  const orderOf = (p: Awaited<ReturnType<typeof prepare>>) => decodeOrder(base64.decode(p.unsigned), chain)
  return { node, open, mine, other, holdings, prepare, problem, send, orderOf }
}

describe('transfers', () => {
  it('sends SUI from every place where it can be', async () => {
    const w = await world()
    expect((await w.holdings()).map((h) => h.balance)).toEqual([0n, 0n])
    // Three objects, and a part in the balance of the address itself.
    for (const n of [2n, 1n, 3n]) w.node.fund(w.mine, n * COIN)
    w.node.fund(w.mine, 4n * COIN, SUI, true)
    expect((await w.holdings())[0]!.balance).toBe(10n * COIN)
    const first = await w.prepare({ amount: 4n * COIN })
    expect(first.transfer).toEqual({ to: w.other, asset: 'native', amount: 4n * COIN })
    expect(w.orderOf(first)).toMatchObject({ held: 0n, coins: [], last: 1350 })
    expect(w.orderOf(first).gas).toHaveLength(2)
    expect(first.notes).toEqual(['unused'])
    const { hash, ...sent } = await w.send(first)
    const done = await w.open.outcome({ hash, ...sent })
    expect(done).toMatchObject({ status: 'success' })
    expect((done as { fee: bigint }).fee).toBeLessThan(first.maxFee)
    expect(w.node.balance(w.other)).toBe(4n * COIN)
    // More than the objects hold, so the rest comes from the balance.
    const second = await w.prepare({ amount: 5n * COIN, pending: [hash] })
    expect(w.orderOf(second)).toMatchObject({ gas: [], first: 1350, last: 1350 })
    expect([w.orderOf(second).coins.length, w.orderOf(second).held > 0n]).toEqual([2, true])
    await w.send(second)
    const rest = w.node.balance(w.mine)
    const all = await w.prepare({ amount: 'all' })
    expect(all.transfer.amount + all.maxFee).toBe(rest)
    await w.send(all)
    expect(w.node.balance(w.other)).toBe(9n * COIN + all.transfer.amount)
    expect(w.node.balance(w.mine)).toBeLessThan(all.maxFee)
    const { items, hidden } = await w.open.history!(w.mine, [])
    expect(hidden).toBe(0)
    expect(items.map((i) => `${i.direction} ${i.amount} ${i.other === w.other}`)).toEqual([`out ${all.transfer.amount} true`, `out ${5n * COIN} true`, `out ${4n * COIN} true`, `in ${4n * COIN} false`, `in ${3n * COIN} false`, `in ${COIN} false`, `in ${2n * COIN} false`])
  })
  it('sends from an address that holds everything by itself', async () => {
    const w = await world()
    w.node.fund(w.mine, 3n * COIN, SUI, true)
    w.node.fund(w.mine, 9_000_000n, USDC, true)
    const p = await w.prepare()
    expect(w.orderOf(p)).toMatchObject({ gas: [], coins: [], held: COIN })
    await w.send(p)
    await w.send(await w.prepare({ asset: USDC, amount: 'all' }))
    expect([w.node.balance(w.other), w.node.balance(w.other, USDC)]).toEqual([COIN, 9_000_000n])
  })
  it('sends USDC from many objects', async () => {
    const w = await world()
    w.node.fund(w.mine, COIN)
    for (let i = 1n; i <= 60n; i++) w.node.fund(w.mine, i * 1_000_000n, USDC)
    w.node.fund(w.mine, 9999n, USDC) // advertising
    w.node.fund(w.mine, 5_000_000n, USDC, true)
    expect((await w.holdings())[1]!.balance).toBe(1_835_009_999n)
    const some = await w.prepare({ asset: USDC, amount: 100_000_000n })
    expect(some.transfer).toEqual({ to: w.other, asset: USDC, amount: 100_000_000n })
    expect(w.orderOf(some).coins).toHaveLength(2)
    await w.send(some)
    await w.send(await w.prepare({ asset: USDC, amount: 'all' }))
    expect([w.node.balance(w.other, USDC), w.node.balance(w.mine, USDC)]).toEqual([1_835_009_999n, 0n])
    const { items, hidden } = await w.open.history!(w.mine, [])
    expect(hidden).toBe(1)
    expect(items.slice(0, 2).map((i) => [i.direction, i.symbol, i.amount, i.other === w.other, i.fee !== undefined])).toEqual([['out', 'USDC', '1735009999', true, true], ['out', 'USDC', '100000000', true, true]])
  })
  it('explains why a transfer cannot work', async () => {
    const w = await world()
    expect(await w.problem()).toBe('balance')
    w.node.fund(w.mine, 5_000_000n, USDC)
    expect(await w.problem({ asset: USDC, amount: 1_000_000n })).toBe('gas')
    w.node.fund(w.mine, 2n * COIN)
    expect(await w.problem({ amount: 0n })).toBe('amount')
    expect(await w.problem({ amount: 2n * COIN })).toBe('gas')
    expect(await w.problem({ amount: 2n * COIN - 3_000_000n })).toBe('unused')
    expect(await w.problem({ to: `0x${'2'.padStart(64, '0')}` })).toBe('contract')
    expect(await w.problem({ pending: ['4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S'] })).toBe('busy')
    w.node.denied = USDC
    expect(await w.problem({ asset: USDC, amount: 1_000_000n })).toBe('frozen')
    w.node.fund(w.other, 1n)
    expect(await w.problem()).toBe('none')
  })
  it('never lets another coin leave the wallet', async () => {
    const w = await world((body, answer) => {
      // The server gives an expensive coin in place of the one that the user wants to send.
      if (!body.includes(`Coin<${USDC}>`)) return undefined
      return answer.replace(/"address":"0x[0-9a-f]+","version":\d+,"digest":"[^"]+"/, () => { const c = [...w.node.coins.values()].find((x) => x.type.endsWith('WBTC'))!; return `"address":"${c.id}","version":${c.version},"digest":"${c.digest}"` })
    })
    w.node.fund(w.mine, COIN)
    w.node.fund(w.mine, 5_000_000n, USDC)
    w.node.fund(w.mine, 5_000_000n, `0x${'9'.repeat(64)}::wbtc::WBTC`)
    expect(await w.problem({ asset: USDC, amount: 1_000_000n })).toBe('rejected')
  })
  it('refuses what a dishonest server says', async () => {
    let part: Change = () => undefined
    const w = await world((...p) => part(...p))
    w.node.fund(w.mine, 2n * COIN)
    part = (_, a) => a.replace(/"computationCost":\d+/, '"computationCost":900000000')
    expect(await w.problem()).toBe('rejected')
    part = (_, a) => a.replace(/"totalBalance":"\d+"/, '"totalBalance":null')
    await expect(w.holdings()).rejects.toThrow('whole number')
    part = () => '{"errors":[{"message":"busy","extensions":{"code":"INTERNAL_SERVER_ERROR"}}]}'
    await expect(w.holdings()).rejects.toThrow('busy')
    await expect(world((_, a) => a.replace(chain, networkById('sui-testnet')!.genesis!))).rejects.toThrow('Not Sui')
  })
  it('knows a refusal from a lost connection', async () => {
    let part: Change = () => undefined
    const w = await world((...p) => part(...p))
    w.node.fund(w.mine, 3n * COIN)
    const prepared = await w.prepare()
    const no = '{"data":null,"errors":[{"message":"Transaction Expired","extensions":{"code":"BAD_USER_INPUT"}}]}'
    const attempt = (first: string | Error, second: string | Error) => { part = (body, _, host) => (!body.includes('executeTransaction') ? undefined : host === 'a.example' ? first : second); return w.send(prepared).then(() => 'sent', (e) => (e instanceof Refused ? 'refused' : 'unsure')) }
    expect(await attempt(no, no)).toBe('refused')
    expect(await attempt(no, new Error('gone'))).toBe('unsure')
    expect(await attempt(no, no.replace('BAD_USER_INPUT', 'INTERNAL_SERVER_ERROR'))).toBe('unsure')
    part = () => undefined
    await w.send(prepared)
    await w.send(prepared) // sending the same transfer twice does no harm
    // It is not refused either when its coins look used, because it used them itself.
    expect(await attempt(no, no)).toBe('sent')
    expect(w.node.balance(w.other)).toBe(COIN)
  })
  it('gives up on a transfer only after the days that could take it', async () => {
    let part: Change = () => undefined
    const w = await world((...p) => part(...p))
    w.node.fund(w.mine, 3n * COIN)
    const lost = { hash: chain, time: Date.now(), expires: (await w.prepare()).expires! }
    expect(await w.open.outcome(lost)).toEqual({ status: 'pending' })
    w.node.epoch++
    part = (_, __, host) => (host === 'b.example' ? new Error('gone') : undefined)
    expect(await w.open.outcome(lost)).toEqual({ status: 'pending' })
    part = () => undefined
    expect(await w.open.outcome(lost)).toEqual({ status: 'failed', fee: 0n })
    // Shortly before midnight, a transfer may also use the next day.
    w.node.started = Date.now() - 86_000_000
    expect((await w.prepare()).expires).toBe(1352)
  })
  it('reads tokens that the user adds', async () => {
    const w = await world()
    const own = `0x${'7'.repeat(64)}::mine::MINE`
    w.node.tokens.set(own, { name: 'My\u202e coin', symbol: 'MINE', decimals: 3 })
    w.node.tokens.set(`0x${'8'.repeat(64)}::usdc::USDC`, { name: 'USD Coin', symbol: 'USDC', decimals: 6 })
    expect(await w.open.lookup(own)).toMatchObject({ token: { symbol: 'MINE', name: 'My coin', decimals: 3, address: own }, problem: 'none' })
    expect((await w.open.lookup(`0x${'8'.repeat(64)}::usdc::USDC`))?.problem).toBe('impostor')
    expect((await w.open.lookup(USDC))?.problem).toBe('known')
    expect(await w.open.lookup(`0x${'6'.repeat(64)}::none::NONE`)).toBeNull()
  })
})
