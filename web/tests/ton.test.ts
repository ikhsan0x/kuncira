import { mnemonicToSeedSync } from '@scure/bip39'
import { base64 } from '@scure/base'
import { bytesToHex, hexToBytes } from 'viem'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { TonNode, boxOf } from '../e2e/ton'
import { KINDS, otherKind } from '../src/lib/chain'
import { networkById, type Family } from '../src/lib/chain/networks'
import { accountOf, MAINNET } from '../src/lib/chain/ton/address'
import { cell, fromBag, hexBag, toBag } from '../src/lib/chain/ton/cell'
import { openTon } from '../src/lib/chain/ton/chain'
import { decodeOrder, encodeOrder, tokenAccount } from '../src/lib/chain/ton/message'
import { TonServers } from '../src/lib/chain/ton/servers'
import { Refused, type TransferRequest } from '../src/lib/chain/types'
import { newMnemonic } from '../src/lib/vault/entropy'
import { checkPhrase } from '../src/lib/vault/phrase'
import { SIGNERS } from '../src/lib/vault/signers'
import vectors from '../../shared/test-vectors/ton.json'

const network = networkById('ton')!
const usdt = network.tokens[0]!
const kind = KINDS.ton
const mine = vectors.accounts.find((a) => a.family === 'ton' && a.mnemonic === vectors.wallet)!.accounts[0]!

describe('shared vectors', () => {
  it('accounts and addresses', () => {
    for (const v of vectors.accounts) {
      const all = SIGNERS[v.family as Family].addresses(mnemonicToSeedSync(v.mnemonic), 10)
      for (const a of v.accounts) { expect(all[a.index]).toBe(a.address); expect(accountOf(a.address)).toBe(a.account) }
    }
    for (const v of vectors.addresses.accept) expect(kind.check(` ${v.input}\n`).address, v.input).toBe(v.address)
    for (const v of vectors.addresses.reject) expect(kind.check(v.input).problem, v.input).toBe(v.reason)
    const [uq, eq] = [vectors.addresses.accept[0]!.address, vectors.addresses.accept[1]!.address]
    expect(kind.same!(uq, eq)).toBe(true)
    expect(kind.same!(uq, mine.address)).toBe(false)
    expect(kind.fromScan(`ton://transfer/${uq}?amount=1&text=user%2077`)).toEqual({ address: uq, memo: 'user 77' })
    expect(kind.fromScan(uq)).toEqual({ address: uq })
    expect(otherKind(network, SIGNERS['ton-testnet'].addresses(mnemonicToSeedSync(vectors.wallet), 1)[0]!)?.name).toBe('TON Testnet')
  })
  it('token accounts', () => { for (const v of vectors.tokenAccounts) expect(tokenAccount(v.owner, v.master, v.program)).toBe(v.account) })
  it('transfers', async () => {
    const seed = mnemonicToSeedSync(vectors.wallet)
    for (const v of vectors.orders) {
      const { to, asset, amount, memo, bounce, seqno, until, program } = v.order
      const order = { transfer: { to, asset, amount: BigInt(amount), ...(memo ? { memo } : {}) }, bounce, seqno, until, ...(program ? { program } : {}) }
      expect(encodeOrder(MAINNET, mine.account, order), v.name).toBe(v.unsigned)
      const { body, ...read } = decodeOrder(MAINNET, mine.account, v.unsigned)
      expect(read, v.name).toEqual(order)
      expect(toBag(body)).toEqual(hexToBytes(`0x${(JSON.parse(v.unsigned) as { message: string }).message}`))
      const signed = await SIGNERS.ton.sign(seed, 0, v.unsigned)
      expect(signed.split(':')[0], v.name).toBe(v.signed)
      expect(await kind.verify(v.unsigned, signed, mine.address), v.name).toBe(v.hash)
      await expect(SIGNERS.ton.sign(seed, 1, v.unsigned)).rejects.toThrow()
      // The same order for the other network would be another message, so a transfer of test coins can never be repeated with real ones.
      await expect(SIGNERS['ton-testnet'].sign(seed, 0, v.unsigned)).rejects.toThrow('Another account')
    }
  })
  it('refuses a plan that hides something', async () => {
    const plan = (name: string) => JSON.parse(vectors.orders.find((o) => o.name === name)!.unsigned) as { to: string; token: { address: string; program: string } | null; message: string }
    const read = (p: object) => () => decodeOrder(MAINNET, mine.account, JSON.stringify(p))
    const [plain, token] = [plan('TON with a memo'), plan('USDT')]
    expect(read(plain)).not.toThrow()
    expect(read({ ...plain, to: mine.address })).toThrow('Unsupported')
    expect(read({ ...plain, extra: 1 })).toThrow('Unsupported')
    expect(read({ ...plain, token: token.token })).toThrow()
    // Another token than the one whose account gets the order. This is how a dishonest server could try to move USDT.
    expect(read({ ...token, token: { ...token.token, address: vectors.addresses.accept[1]!.address } })).toThrow('Unsupported')
    expect(read({ ...token, token: null })).toThrow()
    expect(() => decodeOrder(MAINNET, vectors.accounts[0]!.accounts[1]!.account, JSON.stringify(token))).toThrow('Another account')
    const signed = await SIGNERS.ton.sign(mnemonicToSeedSync(vectors.wallet), 0, JSON.stringify(plain))
    await expect(kind.verify(JSON.stringify(token), signed, mine.address)).rejects.toThrow('differs')
    await expect(kind.verify(JSON.stringify(plain), signed, vectors.accounts[0]!.accounts[0]!.address)).rejects.toThrow('Another account')
  })
  it('notices every changed bit', () => {
    const bag = hexToBytes(`0x${(JSON.parse(vectors.orders.find((o) => o.name === 'USDT with a memo')!.unsigned) as { message: string }).message}`)
    const good = bytesToHex(fromBag(bag).hash)
    for (let i = 0; i < bag.length - 4; i++) { const changed = bag.slice(); changed[i]! ^= 1; expect(() => fromBag(changed), `byte ${i}`).toThrow() }
    expect(bytesToHex(fromBag(bag).hash)).toBe(good)
    expect(() => fromBag(bag.slice(0, -1))).toThrow()
    expect(() => hexBag('b5ee9c72')).toThrow()
    expect(() => cell().uint(256, 8)).toThrow()
  })
  it('explains the phrases of other TON wallets', () => {
    for (const p of vectors.foreign.accept) expect(checkPhrase(p).problem).toBe('ton')
    for (const p of vectors.foreign.reject) expect(checkPhrase(p).problem).toBe('public')
    expect(checkPhrase('zoo '.repeat(24)).problem).toBe('checksum')
  })
})

// --- the real contracts, in TON's sandbox ---

const TON = 1_000_000_000n
afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks() })
type Change = (path: string, answer: { status: number; body: string }, host: string) => { status: number; body: string } | Error
/** A new wallet and both kinds of servers. `change` can alter any answer, to play a dishonest or broken server. */
function world(change: Change = (_, a) => a, urls = network.rpc) {
  const node = new TonNode()
  const w = { asked: [] as string[], change }
  vi.stubGlobal('fetch', vi.fn(async (input: string, init: RequestInit) => {
    const url = new URL(input)
    const path = url.pathname.replace('/api/v2', '')
    w.asked.push(`${url.host}${path}`)
    const answer = w.change(path, await node.answer(url.host, path, url.searchParams, init.body as string | undefined), url.host)
    if (answer instanceof Error) throw answer
    return new Response(answer.body, { status: answer.status })
  }))
  const chain = openTon(MAINNET, network, new TonServers(network, urls, 0))
  const seed = mnemonicToSeedSync(newMnemonic(12))
  const [me, other, third] = SIGNERS.ton.addresses(seed, 3) as [string, string, string]
  const prepare = async ({ token, ...change }: Partial<TransferRequest> & { token?: boolean } = {}) => {
    const [native, coin] = await chain.holdings(me, [])
    return chain.prepare({ from: me, to: other, holding: token ? coin! : native!, native: native!, amount: TON / 2n, ...change })
  }
  const send = async (prepared: Awaited<ReturnType<typeof prepare>>, account = 0) => {
    const signed = await SIGNERS.ton.sign(seed, account, prepared.unsigned)
    const hash = await kind.verify(prepared.unsigned, signed, [me, other][account]!)
    await chain.broadcast(signed)
    return { hash, signed, outcome: await chain.outcome({ hash, expires: prepared.expires, time: Date.now(), owner: [me, other][account]! }) }
  }
  return Object.assign(w, { node, chain, me, other, third, prepare, send })
}
const later = (ms: number) => { const now = Date.now; vi.spyOn(Date, 'now').mockImplementation(() => now() + ms) }

describe('transfers with the real contracts', () => {
  it('opens the wallet with its first transfer, and then sends everything', async () => {
    const w = world()
    expect((await w.chain.holdings(w.me, [])).map((h) => h.balance)).toEqual([0n, 0n])
    await w.node.fund(w.me, 2n * TON)
    const first = await w.prepare({ memo: 'user-77' })
    expect(first.transfer).toEqual({ to: w.other, asset: 'native', amount: TON / 2n, memo: 'user-77' })
    expect(first.maxFee).toBe(TON / 100n)
    const { hash, outcome } = await w.send(first)
    expect(outcome.status).toBe('success')
    const fee = (outcome as { fee: bigint }).fee
    expect(await w.node.balance(w.me)).toBe(2n * TON - TON / 2n - fee)
    expect(fee).toBeLessThan(TON / 100n)
    const all = await w.prepare({ amount: 'all' })
    expect((await w.send(all)).outcome.status).toBe('success')
    expect(await w.node.balance(w.me)).toBeLessThan(TON / 100n)
    const { items } = await w.chain.history!(w.me, [])
    expect(items.map((i) => [i.direction, i.amount, i.status, i.other === w.other])).toEqual([['out', String(all.transfer.amount), 'success', true], ['out', '500000000', 'success', true], ['in', '2000000000', 'success', false]])
    expect(items[1]).toMatchObject({ hash, fee: String(fee) })
    expect((await w.chain.history!(w.other, [])).items.map((i) => [i.direction, i.amount, i.other === w.me])).toEqual([['in', String(all.transfer.amount), true], ['in', '500000000', true]])
  })
  it('sends USDT, and gets the rest of the TON back', async () => {
    const w = world()
    await w.node.fund(w.me, TON)
    await w.node.setTokens(w.me, 250_000_000n)
    const first = await w.prepare({ token: true, amount: 100_000_000n, memo: 'user-77' })
    expect([first.maxFee, first.notes]).toEqual([60_000_000n, ['refund']])
    const { outcome, hash } = await w.send(first)
    const before = TON - (outcome as { fee: bigint }).fee
    expect(outcome.status).toBe('success')
    expect(await w.node.balance(w.me)).toBe(before)
    expect((outcome as { fee: bigint }).fee).toBeLessThan(TON / 20n)
    expect([await w.node.tokens(w.me), await w.node.tokens(w.other)]).toEqual([150_000_000n, 100_000_000n])
    expect((await w.send(await w.prepare({ token: true, amount: 'all' }))).outcome.status).toBe('success')
    expect(await w.node.tokens(w.other)).toBe(250_000_000n)
    const sent = (await w.chain.history!(w.me, [])).items
    expect(sent.map((i) => [i.direction, i.symbol, i.amount, i.status])).toEqual([['out', 'USDT', '150000000', 'success'], ['out', 'USDT', '100000000', 'success'], ['in', 'TON', '1000000000', 'success']])
    expect(sent[1]!.hash).toBe(hash)
    expect((await w.chain.history!(w.other, [])).items.map((i) => [i.direction, i.symbol, i.amount, i.other === w.me])).toEqual([['in', 'USDT', '150000000', true], ['in', 'USDT', '100000000', true]])
  })
  it('counts a token transfer that failed on the way', async () => {
    const w = world()
    await w.node.fund(w.me, TON)
    await w.node.setTokens(w.me, 100n)
    const prepared = await w.prepare({ token: true, amount: 100n })
    await w.node.setTokens(w.me, 99n)
    const { outcome } = await w.send(prepared)
    expect(outcome.status).toBe('failed')
    expect(await w.node.balance(w.me)).toBe(TON - (outcome as { fee: bigint }).fee)
    expect((await w.chain.history!(w.me, [])).items[0]).toMatchObject({ status: 'failed', direction: 'out', amount: '100' })
  })
  it('explains why a transfer cannot work', async () => {
    const w = world()
    const problem = (change: Partial<TransferRequest> & { token?: boolean }) => w.prepare(change).then((p) => p.notes!.join() || 'none', (e) => e.problem ?? e.message)
    await w.node.setTokens(w.me, 5_000_000n)
    expect(await problem({ token: true, amount: 1n })).toBe('gas') // no TON at all
    await w.node.fund(w.me, TON)
    expect(await problem({ amount: TON })).toBe('gas')
    expect(await problem({ amount: TON + 1n })).toBe('balance')
    expect(await problem({ amount: 0n })).toBe('amount')
    expect(await problem({ pending: ['ab'] })).toBe('busy')
    expect(await problem({ token: true, amount: 1n, to: usdt.address })).toBe('token-contract')
    expect(await problem({ to: boxOf(w.me).toString({ bounceable: false }) })).toBe('contract')
    expect(await problem({ token: true, amount: 1n, to: boxOf(w.me).toString() })).toBe('contract')
    w.node.exchanges.add(accountOf(w.other))
    expect(await problem({})).toBe('memo')
    expect(await problem({ memo: '77' })).toBe('none')
  })
  it('asks for coins back only from addresses that have a contract', async () => {
    const w = world()
    await w.node.fund(w.me, TON)
    const bouncing = kind.check(vectors.addresses.accept[1]!.address).address!
    expect(decodeOrder(MAINNET, accountOf(w.me), (await w.prepare({ to: bouncing })).unsigned)).toMatchObject({ bounce: false, transfer: { to: bouncing } })
    expect(decodeOrder(MAINNET, accountOf(w.me), (await w.prepare({ to: usdt.address })).unsigned)).toMatchObject({ bounce: true })
    // Tether's contract does not take TON, so it comes back.
    await w.send(await w.prepare({ to: usdt.address }))
    expect(await w.node.balance(w.me)).toBeGreaterThan(TON - TON / 100n)
  })
  it('takes the lowest number that any server names for the next order', async () => {
    const w = world()
    await w.node.fund(w.me, TON)
    await w.send(await w.prepare({ amount: 1n }))
    // One server claims that nine more orders came before this one.
    w.change = (path, a, host) => {
      if (host !== 'toncenter.com' || path !== '/getAddressInformation') return a
      const answer = JSON.parse(a.body) as { result: { data: string } }
      if (!answer.result.data) return a
      const data = fromBag(base64.decode(answer.result.data))
      answer.result.data = base64.encode(toBag(cell().uint(10, 32).bits(data.bits.slice(32)).end()))
      return { status: 200, body: JSON.stringify(answer) }
    }
    const order = decodeOrder(MAINNET, accountOf(w.me), (await w.prepare({ amount: 2n })).unsigned)
    expect(order.seqno).toBe(1)
  })
  it('knows a refusal from a lost connection', async () => {
    const w = world()
    await w.node.fund(w.me, 2n * TON)
    const prepared = await w.prepare()
    w.node.loses = true
    w.change = (path, a) => (/sendBoc|message/.test(path) ? new Error('gone') : a)
    await expect(w.send(prepared)).rejects.not.toBeInstanceOf(Refused)
    w.node.loses = false
    w.change = (_, a) => a
    const { hash } = await w.send(await w.prepare()) // the same number, so only one of the two can ever be carried out
    await expect(w.send(prepared)).rejects.toBeInstanceOf(Refused)
    w.change = (path, a, host) => (host === 'tonapi.io' && /message/.test(path) ? { status: 503, body: '' } : a)
    await expect(w.send(prepared)).rejects.not.toBeInstanceOf(Refused)
    expect(await w.chain.outcome({ hash, time: Date.now(), owner: w.me })).toMatchObject({ status: 'success' })
  })
  it('gives up on a lost transfer only when the network would refuse it', async () => {
    const w = world()
    await w.node.fund(w.me, TON)
    w.node.loses = true
    const prepared = await w.prepare()
    const { hash, outcome } = await w.send(prepared)
    expect(outcome).toEqual({ status: 'pending' })
    const sent = { hash, time: Date.now(), expires: prepared.expires, owner: w.me }
    later(12 * 60_000) // this computer's clock alone is not enough
    w.node.ahead = -12 * 60
    expect(await w.chain.outcome(sent)).toEqual({ status: 'pending' })
    w.node.ahead = 0
    expect(await w.chain.outcome(sent)).toEqual({ status: 'failed', fee: 0n })
  })
  it('hides advertising that comes with tiny amounts', async () => {
    const w = world()
    await w.node.fund(w.me, 10_000n, 'Win a prize at example.org')
    await w.node.fund(w.me, TON)
    const page = await w.chain.history!(w.me, [])
    expect([page.items.length, page.hidden]).toEqual([1, 1])
    expect(JSON.stringify(page)).not.toContain('prize')
  })
})

describe('servers', () => {
  it('shares the work, and goes on when one breaks', async () => {
    const w = world((_, a, host) => (host === 'toncenter.com' ? { status: 429, body: '{"ok":false}' } : a))
    await w.node.fund(w.me, TON)
    expect((await w.chain.holdings(w.me, []))[0]!.balance).toBe(TON)
    w.change = (_, a, host) => (host === 'tonapi.io' ? new Error('down') : a)
    expect((await w.chain.holdings(w.me, []))[0]!.balance).toBe(TON)
    w.change = () => ({ status: 429, body: '{}' })
    await expect(w.chain.holdings(w.me, [])).rejects.toThrow('429')
  })
  it('does not trust what they say', async () => {
    const wrong = world((path, a) => (path === '/getMasterchainInfo' ? { status: 200, body: '{"ok":true,"result":{"init":{"root_hash":"x"}}}' } : a), [network.rpc[0]!])
    await expect(wrong.chain.holdings(wrong.me, [])).rejects.toThrow('Not TON')
    const w = world()
    await w.node.setTokens(w.other, 77n)
    // The data of somebody else's token account is no balance.
    w.change = (path, a, host) => {
      if (path !== '/getAddressInformation' && !path.startsWith('/v2/blockchain/accounts/')) return a
      const data = cell().bits('0000').coins(77n).address(accountOf(w.other)).address(accountOf(usdt.address)).end()
      return { status: 200, body: JSON.stringify(host === 'tonapi.io' ? { status: 'active', balance: 5, code: '', data: bytesToHex(toBag(data)).slice(2) } : { ok: true, result: { state: 'active', balance: '5', code: '', data: base64.encode(toBag(data)), sync_utime: 1 } }) }
    }
    await expect(w.chain.holdings(w.me, [])).rejects.toThrow('USDT could not be read')
    w.change = (path, a) => (path === '/getAddressInformation' ? { ...a, body: a.body.replace(/"sync_utime":\d+/, '"sync_utime":9999999999') } : path.startsWith('/v2/blockchain/masterchain') ? { ...a, body: a.body.replace(/"gen_utime":\d+/, '"gen_utime":9999999999') } : a)
    await w.node.fund(w.me, TON)
    await expect(w.prepare()).rejects.toThrow('time makes no sense')
  })
})
