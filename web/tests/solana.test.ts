import { type Hex, hexToBytes, toHex } from 'viem'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { base58 } from '@scure/base'
import { otherKind } from '../src/lib/chain'
import { networkById } from '../src/lib/chain/networks'
import { Servers } from '../src/lib/chain/servers'
import { solana } from '../src/lib/chain/solana'
import { metadataAccount, onCurve, TOKEN, TOKEN_2022, tokenAccount } from '../src/lib/chain/solana/address'
import { caller, openSolana } from '../src/lib/chain/solana/chain'
import { attachSignature, decodeMessage, encodeMessage, verifySigned } from '../src/lib/chain/solana/message'
import { type Chain, Refused, type TransferRequest } from '../src/lib/chain/types'
import { newMnemonic } from '../src/lib/vault/entropy'
import { SIGNERS } from '../src/lib/vault/signers'
import { mnemonicToSeedSync } from '@scure/bip39'
import { SolanaNode, USDC } from '../e2e/solana'
import vectors from '../../shared/test-vectors/solana.json'

const network = networkById('solana')!
const [me, friend] = [vectors.accounts[0]!.accounts[0]!.address, vectors.accounts[1]!.accounts[0]!.address]

describe('shared vectors', () => {
  it('addresses', () => {
    for (const v of vectors.addresses.accept) expect(solana.check(` ${v.input}\n`).address).toBe(v.address)
    for (const v of vectors.addresses.reject) expect(solana.check(v.input).problem, v.input).toBe(v.reason)
    for (const a of vectors.addresses.onCurve) expect(onCurve(a), a).toBe(true)
    for (const a of vectors.addresses.offCurve) expect(onCurve(a), a).toBe(false)
    for (const v of vectors.tokenAccounts) expect(tokenAccount(v.owner, v.mint, v.program)).toBe(v.account)
    expect(metadataAccount(vectors.metadata.mint)).toBe(vectors.metadata.account)
    expect(solana.fromScan(`solana:${me}?amount=1&spl-token=x`).address).toBe(me)
    expect(otherKind(network, 'TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t')?.name).toBe('TRON')
    expect(otherKind(networkById('tron')!, me)?.name).toBe('Solana')
  })
  it('transactions', async () => {
    for (const v of vectors.vectors) {
      const { owner, to, asset, amount, units, unitPrice, blockhash, ...token } = v.transaction as Record<string, string | number> & { owner: string }
      const tx = { owner, units: Number(units), unitPrice: BigInt(unitPrice!), blockhash: String(blockhash), transfer: { to: String(to), asset: String(asset), amount: BigInt(amount!) }, ...(asset === 'native' ? {} : { decimals: Number(token.decimals), program: String(token.program ?? TOKEN) }) }
      expect(encodeMessage(tx), v.name).toBe(v.unsigned)
      expect(decodeMessage(v.unsigned as Hex), v.name).toEqual(tx)
      expect(attachSignature(v.unsigned as Hex, base58.decode(v.hash))).toBe(v.signed)
      expect(await verifySigned(v.unsigned as Hex, v.signed, owner)).toBe(v.hash)
    }
  })
})

describe('messages', () => {
  const [plain, , , , , token] = vectors.vectors
  it('refuses anything but a plain transfer', () => {
    // Every single changed byte must either be refused or change what the review shows.
    for (const v of [plain!, token!]) {
      const bytes = hexToBytes(v.unsigned as Hex)
      const before = JSON.stringify(decodeMessage(v.unsigned as Hex), (_, x) => (typeof x === 'bigint' ? `${x}` : x))
      for (let i = 0; i < bytes.length; i++) {
        const changed = bytes.slice()
        changed[i]! ^= 1
        let after = 'refused'
        try { after = JSON.stringify(decodeMessage(toHex(changed)), (_, x) => (typeof x === 'bigint' ? `${x}` : x)) } catch { /* refused */ }
        expect(after, `byte ${i} of ${v.name}`).not.toBe(before)
      }
      expect(() => decodeMessage(`${v.unsigned}00` as Hex)).toThrow()
      expect(() => decodeMessage(v.unsigned.slice(0, -2) as Hex)).toThrow()
    }
  })
  it('refuses a signature for other bytes or by another account', async () => {
    await expect(verifySigned(token!.unsigned as Hex, plain!.signed, me)).rejects.toThrow('differs')
    await expect(verifySigned(plain!.unsigned as Hex, plain!.signed, friend)).rejects.toThrow('wrong account')
  })
})

// --- real programs, in LiteSVM ---

const SOL = 1_000_000_000n
const LEAST = 329_600n // what an empty account must hold
type Change = (method: string, answer: Record<string, unknown>) => unknown
afterEach(() => { vi.unstubAllGlobals() })

/** A new wallet and a node with coins. `change` can alter any answer, to play a dishonest server. */
function world(change: Change = (_, a) => a) {
  const node = new SolanaNode()
  vi.stubGlobal('fetch', vi.fn(async (_: string, init: RequestInit) => {
    const body = String(init.body)
    const answer = change((JSON.parse(body) as { method: string }).method, node.answer('solana', body) as Record<string, unknown>)
    return answer instanceof Response ? answer : new Response(JSON.stringify(answer))
  }))
  const servers = new Servers(['https://node.example'], async () => {}, ({ error }) => { const e = error as { code: number; message: string; data?: { err: unknown } } | undefined; return e && (e.code !== -32002 || e.data?.err === 'BlockhashNotFound') ? e.message : undefined })
  const chain = openSolana(network, caller(servers), [caller(servers)])
  const seed = mnemonicToSeedSync(newMnemonic(12))
  const [mine, other, third] = SIGNERS.solana.addresses(seed, 3) as [string, string, string]
  const box = (owner: string) => tokenAccount(owner, USDC, TOKEN)
  const prepare = async (change: Partial<TransferRequest> & { token?: boolean } = {}) => {
    const [native, usdc] = await chain.holdings(mine, [])
    return chain.prepare({ from: mine, to: other, holding: change.token ? usdc! : native!, native: native!, amount: SOL / 10n, ...change })
  }
  const send = async (prepared: Awaited<ReturnType<Chain['prepare']>>) => {
    const signed = await SIGNERS.solana.sign(seed, 0, prepared.unsigned)
    const hash = await solana.verify(prepared.unsigned, signed, mine)
    await chain.broadcast(signed)
    return { hash, signed, outcome: await chain.outcome({ hash, expires: prepared.expires, time: Date.now() }) }
  }
  return { node, chain, mine, other, third, box, prepare, send }
}

describe('transfers in the real programs', () => {
  it('sends SOL to a new address, and then everything', async () => {
    const w = world()
    w.node.fund(w.mine, 2n * SOL)
    const before = w.node.balance(w.mine)
    const first = await w.prepare()
    expect(first.notes).toEqual(['unused'])
    const { hash, signed, outcome } = await w.send(first)
    expect(outcome).toEqual({ status: 'success', fee: first.maxFee })
    expect(first.maxFee).toBe(5050n)
    expect(w.node.balance(w.other)).toBe(SOL / 10n)
    expect(w.node.balance(w.mine)).toBe(before - SOL / 10n - first.maxFee)
    await w.chain.broadcast(signed) // sending the same transaction twice does no harm
    expect(w.node.balance(w.other)).toBe(SOL / 10n)
    const all = await w.prepare({ amount: 'all' })
    expect(all.notes).toEqual([])
    expect((await w.send(all)).outcome.status).toBe('success')
    expect(w.node.balance(w.mine)).toBe(0n)
    expect((await w.chain.history!(w.mine, [])).items.map((i) => [i.direction, i.symbol, i.other, i.status, i.hash === hash])).toEqual([['out', 'SOL', w.other, 'success', false], ['out', 'SOL', w.other, 'success', true]])
  })
  it('opens a token account for the recipient, and says what it costs', async () => {
    const w = world()
    w.node.fund(w.mine, SOL)
    w.node.setToken(w.box(w.mine), USDC, w.mine, 250_000_000n)
    const first = await w.prepare({ token: true, amount: 100_000_000n })
    expect(first.notes).toEqual(['unused', 'token-account'])
    expect(first.maxFee).toBeGreaterThan(754_475n)
    expect(first.maxFee).toBeLessThan(754_475n + 12_000n)
    const sent = await w.send(first)
    expect(sent.outcome).toEqual({ status: 'success', fee: first.maxFee })
    expect(w.node.tokens(w.box(w.other))).toBe(100_000_000n)
    w.node.fund(w.other, SOL)
    const second = await w.prepare({ token: true, amount: 'all' })
    expect(second.notes).toEqual([])
    expect(second.maxFee).toBeLessThan(12_000n)
    expect((await w.send(second)).outcome).toEqual({ status: 'success', fee: second.maxFee })
    expect((await w.chain.holdings(w.other, [])).map((h) => h.balance)).toEqual([w.node.balance(w.other), 250_000_000n, 0n])
    const page = await w.chain.history!(w.other, [])
    expect(page.items.map((i) => [i.direction, i.symbol, i.amount, i.other])).toEqual([['in', 'USDC', '150000000', w.mine], ['in', 'USDC', '100000000', w.mine]])
  })
  it('refers to a newer block without changing anything else', async () => {
    const w = world()
    w.node.fund(w.mine, SOL)
    const old = await w.prepare()
    w.node.forget()
    await expect(w.send(old)).rejects.toThrow('simulation failed') // too old, and never passed on
    const fresh = await w.chain.renew!(old)
    expect(fresh.unsigned).not.toBe(old.unsigned)
    expect({ ...fresh, unsigned: '', expires: 0 }).toEqual({ ...old, unsigned: '', expires: 0 })
    expect((await w.send(fresh)).outcome.status).toBe('success')
  })
  it('explains why a transfer cannot work', async () => {
    const w = world()
    const problem = (change: Parameters<typeof w.prepare>[0]) => w.prepare(change).then(() => 'none', (e) => (e.least ? `${e.problem} ${e.least}` : e.problem ?? e.message))
    w.node.setToken(w.box(w.mine), USDC, w.mine, 250_000_000n)
    expect(await problem({ token: true, amount: 1n })).toBe('gas') // no SOL at all
    w.node.fund(w.mine, SOL)
    const balance = w.node.balance(w.mine)
    expect(await problem({ amount: LEAST - 1n })).toBe(`min-new ${LEAST}`)
    expect(await problem({ amount: LEAST })).toBe('none')
    expect(await problem({ amount: balance - 6000n })).toBe(`min-left ${LEAST}`)
    expect(await problem({ amount: balance - 100n })).toBe('gas')
    expect(await problem({ amount: balance + 1n })).toBe('balance')
    expect(await problem({ to: USDC })).toBe('contract')
    expect(await problem({ to: w.box(w.mine) })).toBe('contract') // a token account, copied by mistake
    expect(await problem({ to: w.box(w.third) })).toBe('invalid') // no wallet can have this address
    expect(await problem({ token: true, amount: 1n, to: USDC })).toBe('token-contract')
    w.node.freeze(w.box(w.mine))
    expect(await problem({ token: true, amount: 1n })).toBe('frozen')
  })
  it('gives up on a lost transaction only long after its block', async () => {
    const w = world()
    w.node.fund(w.mine, SOL)
    w.node.loses = true
    const prepared = await w.prepare()
    const { hash } = await w.send(prepared)
    const ago = (minutes: number) => ({ hash, expires: prepared.expires, time: Date.now() - minutes * 60_000 })
    expect(await w.chain.outcome(ago(0))).toEqual({ status: 'pending' })
    expect(await w.chain.outcome(ago(5))).toEqual({ status: 'pending' }) // the network has not moved on
    w.node.forget()
    expect(await w.chain.outcome(ago(1))).toEqual({ status: 'pending' })
    expect(await w.chain.outcome(ago(5))).toEqual({ status: 'failed', fee: 0n })
  })
  it('calls a transfer refused only when every server refuses it', async () => {
    const [yes, no, down] = [async () => 'ok', async () => { throw new Refused('InsufficientFundsForFee') }, async () => { throw new Error('HTTP 503') }]
    const send = (...servers: (() => Promise<unknown>)[]) => openSolana(network, yes, servers).broadcast('').then(() => 'sent', (e: Error) => e.name)
    expect(await send(yes, no)).toBe('sent')
    expect(await send(no, no)).toBe('Refused')
    expect(await send(no, down)).toBe('Error') // it may have arrived
    expect(await send(async () => { throw new Refused('AlreadyProcessed') }, down)).toBe('sent')
  })
  it('does not trust servers', async () => {
    const evil = (change: Change) => { const w = world(change); w.node.fund(w.mine, SOL); w.node.setToken(w.box(w.mine), USDC, w.mine, 250_000_000n); return w }
    const answer = (method: string, result: unknown): Change => (m, a) => (m === method ? { ...a, result } : a)
    await expect(evil((m, a) => (m === 'getMultipleAccounts' ? new Response('{}', { status: 429 }) : a)).prepare()).rejects.toThrow('429')
    await expect(evil(answer('getMultipleAccounts', { value: [] })).prepare()).rejects.toThrow('makes no sense')
    await expect(evil(answer('getFeeForMessage', { value: null })).prepare()).rejects.toThrow('fee')
    await expect(evil(answer('getLatestBlockhash', { value: { blockhash: 'abc', lastValidBlockHeight: 1 } })).prepare()).rejects.toThrow()
    // Balances of another owner or another coin are not shown as one's own.
    const w = evil((_, a) => a)
    w.node.setToken(w.box(w.mine), USDC, w.other, 9n)
    expect((await w.chain.holdings(w.mine, []))[1]!.balance).toBe(0n)
    // Other people's high prices are followed only up to a limit.
    const busy = evil((_, a) => a)
    busy.node.price = 900_000_000
    expect((await busy.prepare()).maxFee).toBe(5000n + 1000n)
  })
  it('looks up tokens, and refuses those that limit transfers', async () => {
    const mint = SIGNERS.solana.addresses(mnemonicToSeedSync(newMnemonic(12)), 1)[0]!
    const parsed = (program: string, extensions: object[], name = 'Free Money') => world((m, a) => (m === 'getMultipleAccounts' ? { ...a, result: { value: [{ owner: program, data: { parsed: { type: 'mint', info: { decimals: 9, extensions: [{ extension: 'tokenMetadata', state: { name, symbol: 'USDC' } }, ...extensions] } } } }, null] } } : a)).chain.lookup(mint)
    expect(await parsed(TOKEN_2022, [])).toMatchObject({ problem: 'impostor', token: { symbol: 'USDC', decimals: 9, program: TOKEN_2022 } })
    expect(await parsed(TOKEN_2022, [{ extension: 'transferFeeConfig', state: { newerTransferFee: { transferFeeBasisPoints: 100 }, olderTransferFee: { transferFeeBasisPoints: 0 } } }])).toMatchObject({ problem: 'unsupported' })
    expect(await parsed(TOKEN_2022, [{ extension: 'transferFeeConfig', state: { newerTransferFee: { transferFeeBasisPoints: 0 } } }, { extension: 'transferHook', state: { programId: null } }])).toMatchObject({ problem: 'impostor' })
    expect(await parsed(TOKEN_2022, [{ extension: 'nonTransferable' }])).toMatchObject({ problem: 'unsupported' })
    expect(await parsed('11111111111111111111111111111111', [])).toBeNull()
    expect(await world().chain.lookup(USDC)).toMatchObject({ problem: 'known' })
  })
})
