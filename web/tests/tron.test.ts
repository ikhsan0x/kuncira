import { bytesToHex, type Hex, hexToBytes } from 'viem'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { kindOf, otherKind } from '../src/lib/chain'
import { networkById } from '../src/lib/chain/networks'
import { decodeFields, encodeFields } from '../src/lib/chain/protobuf'
import { Servers } from '../src/lib/chain/servers'
import { tron } from '../src/lib/chain/tron'
import { fromEvm, toEvm } from '../src/lib/chain/tron/address'
import { openTron } from '../src/lib/chain/tron/chain'
import { readRows } from '../src/lib/chain/tron/history'
import { attachSignature, decodeTransaction, encodeTransaction, verifySigned } from '../src/lib/chain/tron/transaction'
import type { Holding } from '../src/lib/chain/types'
import vectors from '../../shared/test-vectors/tron.json'

const network = networkById('tron')!
const usdt = network.tokens[0]!
const [me, friend] = [vectors.accounts[0]!.accounts[0]!.address, vectors.accounts[1]!.accounts[0]!.address]
const TRX = 1_000_000n
afterEach(() => { vi.unstubAllGlobals() })

describe('shared vectors', () => {
  it('addresses', () => {
    for (const v of vectors.addresses.accept) { expect(tron.check(` ${v.input}\n`).address).toBe(v.address); expect(toEvm(v.address)).toBe(v.evm); expect(fromEvm(v.evm as Hex)).toBe(v.address) }
    for (const v of vectors.addresses.reject) expect(tron.check(v.input).problem, v.input).toBe(v.reason)
    expect(tron.fromScan(`tron:${me}?amount=5`).address).toBe(me)
    expect(otherKind(network, '0x70997970C51812dc3A010C7d01b50e0d17dc79C8')?.name).toBe('EVM')
    expect(otherKind(networkById('base')!, me)?.name).toBe('TRON')
    expect(otherKind(network, me)).toBeUndefined()
    expect(kindOf(network)).toBe(tron)
  })
  it('transactions', async () => {
    for (const v of vectors.vectors) {
      const t = v.transaction
      const tx = {
        blockNumber: hexToBytes(`0x${vectors.block.hash.slice(12, 16)}`), blockHash: hexToBytes(`0x${vectors.block.hash.slice(16, 32)}`),
        expiration: BigInt(t.expiration), timestamp: BigInt(t.timestamp), feeLimit: BigInt(t.feeLimit), owner: t.owner, transfer: { to: t.to, asset: t.asset, amount: BigInt(t.amount) },
      }
      expect(encodeTransaction(tx), v.name).toBe(v.unsigned)
      expect(decodeTransaction(v.unsigned as Hex), v.name).toEqual(tx)
      expect(await verifySigned(v.unsigned as Hex, attachSignature(v.unsigned as Hex, v.signature as Hex), t.owner)).toBe(v.hash)
    }
  })
})

describe('transactions', () => {
  const [plain, , , , , , token] = vectors.vectors
  it('refuses anything but a plain transfer', () => {
    const raw = decodeFields(hexToBytes(plain!.unsigned as Hex))
    const change = (number: number, value: bigint | Uint8Array) => bytesToHex(encodeFields([...new Map([...raw, [number, value]])].sort(([a], [b]) => a - b)))
    expect(() => decodeTransaction(change(10, Uint8Array.of(1)))).toThrow('Unsupported') // a note
    expect(() => decodeTransaction(change(9, Uint8Array.of(1)))).toThrow('Unsupported')
    expect(() => decodeTransaction(`${plain!.unsigned}00` as Hex)).toThrow()
    expect(() => decodeTransaction(plain!.unsigned.slice(0, -2) as Hex)).toThrow()
    expect(() => decodeTransaction(plain!.unsigned.replace('5472616e73666572', '5472616e73666573') as Hex)).toThrow('Unsupported') // another type name
    expect(() => decodeTransaction(token!.unsigned.replace('a9059cbb', '095ea7b3') as Hex)).toThrow('Unsupported') // approve
  })
  it('refuses a signature for other bytes or by another account', async () => {
    const signed = attachSignature(plain!.unsigned as Hex, plain!.signature as Hex)
    await expect(verifySigned(token!.unsigned as Hex, signed, me)).rejects.toThrow('differs')
    await expect(verifySigned(plain!.unsigned as Hex, signed, friend)).rejects.toThrow('wrong account')
  })
})

/** A node that answers from a table. Each answer can be changed to play a dishonest server. */
function node(change: Record<string, unknown> = {}) {
  const word = (n: bigint) => n.toString(16).padStart(64, '0')
  const answers: Record<string, unknown> = {
    '/wallet/getblockbynum': { blockID: '00000000000000001ebf88508a03865c71d452e25f4d51194196a1d22b6653dc' },
    '/wallet/getblock': { blockID: vectors.block.hash, block_header: { raw_data: { number: vectors.block.number, timestamp: vectors.block.header.timestamp } } },
    '/wallet/getaccountresource': { freeNetLimit: 600 },
    '/wallet/getchainparameters': { chainParameter: [{ key: 'getEnergyFee', value: 100 }, { key: 'getTransactionFee', value: 1000 }, { key: 'getCreateAccountFee', value: 100_000 }, { key: 'getCreateNewAccountFeeInSystemContract', value: 1_000_000 }] },
    [`/wallet/getaccount ${me}`]: { address: me, balance: 100_000_000 },
    [`/wallet/getaccount ${friend}`]: {},
    'balanceOf(address)': { result: { result: true }, constant_result: [word(250_000_000n)], energy_used: 4000 },
    'transfer(address,uint256)': { result: { result: true }, constant_result: [word(0n)], energy_used: 64_285 },
    ...change,
  }
  const asked: string[] = []
  vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
    const [path, body] = [new URL(url).pathname, JSON.parse(String(init.body ?? '{}')) as Record<string, string>]
    asked.push(path)
    const answer = answers[body.function_selector ?? ''] ?? answers[`${path} ${body.address}`] ?? answers[path] ?? {}
    return answer instanceof Response ? answer.clone() : new Response(JSON.stringify(answer))
  }))
  return { chain: openTron(network, new Servers(['https://node.example'], async () => {})), asked }
}
const coin = (balance: bigint, asset = 'native'): Holding => ({ network, asset, symbol: 'X', name: 'X', decimals: 6, balance, price: null })
const request = { from: me, to: friend, holding: coin(100n * TRX), native: coin(100n * TRX), amount: 5n * TRX }

describe('one network', () => {
  it('reads balances, also of an address that is not active yet', async () => {
    expect((await node().chain.holdings(me, [])).map((h) => h.balance)).toEqual([100n * TRX, 250n * TRX])
    expect((await node().chain.holdings(friend, [])).map((h) => h.balance)).toEqual([0n, 250n * TRX])
  })
  it('never takes a limit or an error for an empty account', async () => {
    const limited = new Response('{}', { status: 429 })
    await expect(node({ [`/wallet/getaccount ${me}`]: limited }).chain.holdings(me, [])).rejects.toThrow('429')
    await expect(node({ [`/wallet/getaccount ${me}`]: { address: friend, balance: 7 } }).chain.holdings(me, [])).rejects.toThrow('another account')
    await expect(node({ [`/wallet/getaccount ${me}`]: { address: me, balance: 1.5 } }).chain.holdings(me, [])).rejects.toThrow('whole number')
    await expect(node({ 'balanceOf(address)': { result: { code: 'SERVER_BUSY' } } }).chain.holdings(me, [])).rejects.toThrow('USDT could not be read')
  })
  it('counts what a transfer costs', async () => {
    const fee = async (change: Record<string, unknown>, more = {}) => { const p = await node(change).chain.prepare({ ...request, ...more }); return [p.maxFee, p.notes] }
    const active = { [`/wallet/getaccount ${friend}`]: { address: friend } }
    expect(await fee({})).toEqual([1_100_000n, ['activation']])
    expect(await fee(active)).toEqual([0n, []])
    expect((await fee({ ...active, '/wallet/getaccountresource': { freeNetLimit: 600, freeNetUsed: 500 } }))[0]).toBeGreaterThan(260_000n)
    const token = { holding: coin(250n * TRX, usdt.address) }
    expect(await fee({}, token)).toEqual([(64_285n * 11n / 10n) * 100n, []])
    expect((await fee({ '/wallet/getaccountresource': { freeNetLimit: 600, EnergyLimit: 90_000 } }, token))[0]).toBe(0n)
  })
  it('sends everything, down to the last sun', async () => {
    const { transfer, maxFee, unsigned } = await node().chain.prepare({ ...request, amount: 'all' })
    expect(transfer.amount + maxFee).toBe(100n * TRX)
    expect(tron.read(unsigned, me)).toEqual(transfer)
  })
  it('explains why a transfer cannot work', async () => {
    const problem = (change: Record<string, unknown>, more = {}) => node(change).chain.prepare({ ...request, ...more }).then(() => 'none', (e) => e.problem ?? e.message)
    const token = coin(250n * TRX, usdt.address)
    expect(await problem({}, { to: me })).toBe('self')
    expect(await problem({}, { holding: token, to: usdt.address })).toBe('token-contract')
    expect(await problem({ [`/wallet/getaccount ${friend}`]: { address: friend, type: 'Contract' } })).toBe('contract')
    expect(await problem({}, { amount: 101n * TRX })).toBe('balance')
    expect(await problem({}, { amount: 99n * TRX })).toBe('gas') // activating the address costs more than what is left
    expect(await problem({}, { holding: token, native: coin(1n * TRX) })).toBe('gas')
    expect(await problem({ 'transfer(address,uint256)': { result: { result: true, message: 'REVERT opcode executed' }, constant_result: [''], energy_used: 5 } }, { holding: token })).toBe('rejected')
    // A server that asks for an absurd fee, or that is not on this chain.
    expect(await problem({ 'transfer(address,uint256)': { result: { result: true }, constant_result: ['00'], energy_used: 90_000_000 } }, { holding: token })).toBe('rejected')
    expect(await problem({ '/wallet/getblock': { blockID: vectors.block.hash, block_header: { raw_data: { number: 5, timestamp: 1 } } } })).toContain('makes no sense')
  })
  it('knows a refusal from a node that has a problem', async () => {
    const send = (answer: object) => node({ '/wallet/broadcasthex': answer }).chain.broadcast('0x00').then(() => 'sent', (e) => e.name)
    expect(await send({ result: true, code: 'SUCCESS' })).toBe('sent')
    expect(await send({ code: 'DUP_TRANSACTION_ERROR' })).toBe('sent')
    expect(await send({ code: 'CONTRACT_VALIDATE_ERROR', message: '6e6f' })).toBe('Refused')
    expect(await send({ code: 'SERVER_BUSY' })).toBe('Error')
    expect(await send({ Error: 'limit' })).toBe('Error')
    // One server took it and lost the connection, and the other one sees that the coins are gone.
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      if (url.startsWith('https://a.') && url.includes('broadcast')) throw new TypeError('fetch failed')
      return new Response(JSON.stringify(url.includes('broadcast') ? { code: 'CONTRACT_VALIDATE_ERROR' } : {}))
    }))
    const both = openTron(network, new Servers(['https://a.example', 'https://b.example'], async () => {}))
    expect(await both.broadcast('0x00').catch((e: Error) => e.name)).toBe('TypeError')
  })
  it('takes the end of a transaction from its bytes, also when a server is ahead of time', async () => {
    const ahead = Date.now() + 5 * 3_600_000
    const block = { blockID: vectors.block.hash, block_header: { raw_data: { number: vectors.block.number, timestamp: ahead } } }
    const { expires, stale } = await node({ '/wallet/getblock': block }).chain.prepare(request)
    expect(expires).toBe(ahead + 600_000)
    expect(stale).toBeLessThanOrEqual(Date.now() + 600_000)
    expect(await node({ '/wallet/getblock': { ...block, block_header: { raw_data: { number: 1, timestamp: ahead * 2 } } } }).chain.outcome({ hash: vectors.vectors[0]!.hash, time: 0, expires })).toEqual({ status: 'pending' })
  })
  it('follows a transaction, and gives up only long after it expired', async () => {
    const hash = vectors.vectors[0]!.hash
    const look = (answer: object, expires?: number, change = {}) => node({ '/wallet/gettransactioninfobyid': answer, ...change }).chain.outcome({ hash, time: 0, expires })
    expect(await look({ id: hash, fee: 345_000, receipt: { result: 'SUCCESS' } })).toEqual({ status: 'success', fee: 345_000n })
    expect(await look({ id: hash, receipt: { net_usage: 265 } })).toEqual({ status: 'success', fee: 0n })
    expect(await look({ id: hash, fee: 9, result: 'FAILED', receipt: { result: 'OUT_OF_ENERGY' } })).toEqual({ status: 'failed', fee: 9n })
    expect(await look({})).toEqual({ status: 'pending' })
    const old = Date.now() - 3_600_000
    const at = (timestamp: number) => ({ '/wallet/getblock': { blockID: vectors.block.hash, block_header: { raw_data: { number: 1, timestamp } } } })
    expect(await look({}, old, at(Date.now()))).toEqual({ status: 'failed', fee: 0n })
    expect(await look({}, old, at(old))).toEqual({ status: 'pending' }) // this node is far behind
    expect(await look({}, Date.now() - 60_000, at(Date.now()))).toEqual({ status: 'pending' })
  })
})

describe('history', () => {
  const row = (amount: number, from = friend, to = me, ret = 'SUCCESS') => ({ txID: 'ab'.repeat(32), block_timestamp: 1_797_716_265_000, ret: [{ contractRet: ret }], raw_data: { contract: [{ type: 'TransferContract', parameter: { value: { amount, owner_address: `41${toEvm(from).slice(2)}`, to_address: `41${toEvm(to).slice(2)}` } } }] } })
  const token = (value: string, address = usdt.address, type = 'Transfer') => ({ transaction_id: 'cd'.repeat(32), block_timestamp: 1_797_938_844_000, from: friend, to: me, type, value, token_info: { address, symbol: 'USDT', decimals: 2 } })
  it('keeps known coins, and hides fakes and tiny amounts', () => {
    const page = readRows(network, me, [row(5_000_000), row(5), row(1_000_000, me, friend, 'OUT_OF_ENERGY'), { txID: 'x' }, { ...row(1), raw_data: { contract: [{ type: 'TriggerSmartContract' }] } }], [token('480000'), token('1'), token('900000', friend), token('5', usdt.address, 'Approval')], [])
    expect(page.items.map((i) => [i.direction, i.symbol, i.decimals, i.amount, i.status])).toEqual([['in', 'TRX', 6, '5000000', 'success'], ['out', 'TRX', 6, '1000000', 'failed'], ['in', 'USDT', 6, '480000', 'success']])
    expect(page.hidden).toBe(3)
  })
})
