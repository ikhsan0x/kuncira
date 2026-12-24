import { encodeFunctionData, erc20Abi, type Hex, serializeTransaction } from 'viem'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { checkRpcUrl } from '../src/lib/chain/endpoint'
import { fetchHistory, mergeHistory } from '../src/lib/chain/etherscan'
import { networkById } from '../src/lib/chain/networks'
import { evm } from '../src/lib/chain/evm'
import { readTransfer } from '../src/lib/chain/evm/read'
import { verifySigned } from '../src/lib/chain/evm/transfer'
import { imitates } from '../src/lib/chain/token-info'
import lookAlikes from '../../shared/test-vectors/look-alikes.json'
import txs from '../../shared/test-vectors/transactions.json'

const eth = networkById('ethereum')!
const me = '0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266'
const other = '0x70997970C51812dc3A010C7d01b50e0d17dc79C8'
const hash = (n: number) => `0x${n.toString(16).padStart(64, '0')}` as Hex
const reply = (bodies: unknown[]) => { const q = [...bodies]; return vi.fn(async () => new Response(JSON.stringify(q.shift()))) as unknown as typeof fetch }

describe('names of tokens', () => {
  it('are compared by how they look', () => {
    const network = networkById(lookAlikes.network)!
    expect(lookAlikes.imitations.filter((name) => !imitates(network, name))).toEqual([])
    expect(lookAlikes.others.filter((name) => imitates(network, name))).toEqual([])
  })
})

describe('transfer', () => {
  it('reads every shared vector back from its bytes', async () => {
    for (const v of txs.vectors) {
      const t = readTransfer(v.unsigned as Hex)
      const isToken = v.transaction.data !== '0x'
      expect(t.chainId).toBe(v.transaction.chainId)
      expect(t.asset === 'native').toBe(!isToken)
      if (!isToken) { expect(t.to).toBe(v.transaction.to); expect(t.amount).toBe(BigInt(v.transaction.value)) }
      expect(await verifySigned(v.unsigned as Hex, v.signed as Hex, txs.from as Hex)).toBe(v.hash)
    }
  })
  it('refuses a signature for other bytes or by another account', async () => {
    const [a, b] = txs.vectors
    await expect(verifySigned(a!.unsigned as Hex, b!.signed as Hex, txs.from as Hex)).rejects.toThrow('differs')
    await expect(verifySigned(a!.unsigned as Hex, a!.signed as Hex, other)).rejects.toThrow('wrong account')
  })
  it('refuses anything that is not a plain transfer', () => {
    const base = { type: 'eip1559', chainId: 1, nonce: 0, to: other, gas: 50000n, maxFeePerGas: 1n, maxPriorityFeePerGas: 1n } as const
    const transfer = encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [other, 5n] })
    const bad = [
      { ...base, data: encodeFunctionData({ abi: erc20Abi, functionName: 'approve', args: [other, 2n ** 256n - 1n] }) },
      { ...base, data: '0x12345678' as Hex },
      { ...base, data: transfer, value: 1n },
      { ...base, data: `${transfer}00` as Hex },
    ]
    for (const tx of bad) expect(() => readTransfer(serializeTransaction(tx))).toThrow()
    expect(readTransfer(serializeTransaction({ ...base, data: transfer }))).toMatchObject({ to: other, amount: 5n })
  })
})

describe('servers', () => {
  afterEach(() => { vi.unstubAllGlobals() })
  const [signed, id] = [txs.vectors[0]!.signed, txs.vectors[0]!.hash]
  type Rule = (method: string) => unknown
  let worlds = 0
  /** Two servers. A rule gives the result of a method, an error to report, or nothing when the server does not answer. */
  function open(...rules: Rule[]) {
    const urls = rules.map((_, i) => `https://s${i}.example/${worlds}`)
    worlds++
    vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
      const ask = JSON.parse(String(init.body)) as { id: number; method: string }
      const answer = ask.method === 'eth_chainId' ? '0x1' : rules[urls.indexOf(String(url).replace(/\/$/, ''))]!(ask.method)
      if (answer === undefined) throw new TypeError('fetch failed')
      return new Response(JSON.stringify({ jsonrpc: '2.0', id: ask.id, ...(answer instanceof Error ? { error: { code: -32000, message: answer.message } } : { result: answer }) }))
    }))
    return evm.open({ ...eth, rpc: urls })
  }
  const sends = (answer: unknown, known: unknown = null): Rule => (method) => (method === 'eth_sendRawTransaction' ? answer : method === 'eth_getTransactionByHash' ? known : null)
  const send = async (...rules: Rule[]) => (await open(...rules)).broadcast(signed).then(() => 'sent', (e: Error) => (e.name === 'Refused' ? 'refused' : 'unsure'))
  it('calls a transfer refused only when every server refuses it', { timeout: 20_000 }, async () => {
    const [poor, busy, used] = [new Error('insufficient funds for gas * price + value'), new Error('Request exceeds defined limit.'), new Error('nonce too low')]
    expect(await send(sends(id), sends(poor))).toBe('sent')
    expect(await send(sends(poor), sends(new Error('already known')))).toBe('sent')
    expect(await send(sends(poor), sends(poor))).toBe('refused')
    expect(await send(sends(undefined), sends(poor))).toBe('unsure') // it may have arrived
    expect(await send(sends(undefined), sends(busy))).toBe('unsure')
    expect(await send(sends(new Error('screening unavailable')), sends(poor))).toBe('unsure')
    expect(await send(sends(used), sends(used))).toBe('refused')
    expect(await send(sends(used), sends(used, { hash: id }))).toBe('sent') // it was faster than the answer
  })
  it('gives up on a transfer that no server knows', { timeout: 20_000 }, async () => {
    const after = async (minutes: number, ...rules: Rule[]) => (await open(...rules)).outcome({ hash: id, time: Date.now() - minutes * 60_000 }).then((o) => o.status, () => 'unsure')
    expect(await after(59, sends(id), sends(id))).toBe('pending')
    expect(await after(61, sends(id), sends(id))).toBe('failed')
    expect(await after(61, sends(id), sends(id, { hash: id }))).toBe('pending')
    expect(await after(61, sends(id), sends(id, undefined))).toBe('failed')
    expect(await after(61, sends(id), sends(id, new Error('rate limit')))).toBe('unsure')
  })
})

describe('history', () => {
  const row = { hash: hash(1), from: other, to: me.toLowerCase(), value: '200000000000000000', timeStamp: '1766000000', isError: '0', input: '0x' }
  const usdc = eth.tokens[0]!
  it('keeps known coins and hides scams', async () => {
    const page = await fetchHistory(eth, me, 'K', [], reply([
      { status: '1', message: 'OK', result: [row, { ...row, hash: hash(2), from: me, to: other, isError: '1' }, { ...row, hash: hash(3), value: '0', input: '0xa9059cbb' }, { ...row, hash: 'nonsense' }, { ...row, value: '-5' }] },
      { status: '1', message: 'OK', result: [
        { ...row, hash: hash(4), contractAddress: usdc.address.toLowerCase(), value: '412500000', tokenSymbol: 'FAKE', tokenDecimal: '2' },
        { ...row, hash: hash(5), contractAddress: other, tokenSymbol: 'visit-scam.example' },
        { ...row, hash: hash(6), contractAddress: usdc.address, value: '0' },
      ] },
    ]))
    expect(page.items.map((i) => [i.direction, i.symbol, i.decimals, i.status])).toEqual([['in', 'ETH', 18, 'success'], ['out', 'ETH', 18, 'failed'], ['in', 'USDC', 6, 'success']])
    expect(page.hidden).toBe(2)
    expect(page.problem).toBeUndefined()
  })
  it('explains why nothing came back', async () => {
    const no = (result: string) => reply([{ status: '0', message: 'NOTOK', result }])
    expect((await fetchHistory(eth, me, 'K', [], no('Free API access is not supported for this chain. Please upgrade your api plan'))).problem).toBe('plan')
    expect((await fetchHistory(eth, me, 'K', [], no('Invalid API Key (#err2)'))).problem).toBe('key')
    expect((await fetchHistory(eth, me, 'K', [], no('Max calls per sec rate limit reached (3/sec)'))).problem).toBe('limit')
    expect((await fetchHistory(eth, me, 'K', [], (async () => { throw new TypeError('offline') }) as typeof fetch)).problem).toBe('offline')
    expect(await fetchHistory(eth, me, 'K', [], reply([{ status: '0', message: 'No transactions found', result: [] }, { status: '0', message: 'No transactions found', result: [] }]))).toEqual({ items: [], hidden: 0 })
  })
  it('merges local and fetched entries once', () => {
    const local = { hash: hash(9), networkId: 'ethereum', direction: 'out', other, asset: 'native', symbol: 'ETH', decimals: 18, amount: '1', time: 5, status: 'pending' } as const
    expect(mergeHistory([local], [{ ...local, status: 'success', time: 6 }, { ...local, hash: hash(8), time: 9 }]).map((i) => [i.hash, i.status])).toEqual([[hash(8), 'pending'], [hash(9), 'success']])
  })
})

it('accepts only safe RPC addresses', () => {
  expect(checkRpcUrl('https://rpc.example.org/key')).toBe('https://rpc.example.org/key')
  expect(checkRpcUrl('http://localhost:8545')).toBe('http://localhost:8545/')
  for (const bad of ['http://rpc.example.org', 'ws://localhost:1', 'javascript:alert(1)', 'rpc.example.org', '']) expect(checkRpcUrl(bad)).toBeNull()
})
