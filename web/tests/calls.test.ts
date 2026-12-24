import { encodeAbiParameters, encodeEventTopics, encodeFunctionData, erc20Abi, erc721Abi, type Hex, hashTypedData, numberToHex, pad, parseAbi, recoverTypedDataAddress } from 'viem'
import { describe, expect, it } from 'vitest'
import { isContract, takingBack } from '../src/lib/chain/evm/call'
import { approve, readApproval, readCall, readTransfer } from '../src/lib/chain/evm/read'
import { mentioned, PERMIT2, readPermissions, type Trial, tryOut, UNLIMITED, worst } from '../src/lib/chain/evm/simulate'
import { definition, forSigning, listTypedData, readTypedData } from '../src/lib/chain/evm/typed-data'
import { readPermits } from '../src/lib/dapp/permits'
import { isUnlimited, risksOf } from '../src/lib/dapp/risks'
import calls from '../../shared/test-vectors/calls.json'
import transactions from '../../shared/test-vectors/transactions.json'
import typed from '../../shared/test-vectors/typed-data.json'

const me = '0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266'
const shop = '0x70997970C51812dc3A010C7d01b50e0d17dc79C8'
const usdc = '0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913'
const problem = async (run: () => unknown) => { try { await run() } catch (e) { return (e as Error).message } return 'nothing' }

describe('calls of contracts', () => {
  it('are kept apart from transfers', () => {
    for (const v of calls.vectors) { expect(() => readCall(v.unsigned as Hex), v.name).not.toThrow(); expect(() => readTransfer(v.unsigned as Hex), v.name).toThrow() }
    for (const v of calls.refused) expect(() => readCall(v.unsigned as Hex), v.name).toThrow()
    for (const v of transactions.vectors) expect(() => readCall(v.unsigned as Hex), v.name).toThrow()
    expect(readCall(calls.vectors.find((v) => v.name === 'a call that also pays')!.unsigned as Hex)).toMatchObject({ to: shop, value: 1n, data: '0xd0e30db0', chainId: 8453, nonce: 7 })
  })
  it('are a permission only when they are exactly that', () => {
    expect(readApproval(approve(shop, 5n))).toEqual({ spender: shop, amount: 5n })
    expect(readApproval(`${approve(shop, 5n)}00`)).toBeNull()
    expect(readApproval(encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [shop, 5n] }))).toBeNull()
    // An address with something in the bytes that nobody looks at.
    expect(readApproval(approve(shop, 5n).replace('0x095ea7b300', '0x095ea7b301') as Hex)).toBeNull()
  })
  it('go only to contracts, and every server has to say so', async () => {
    const says = (...codes: (Hex | undefined | Error)[]) => isContract(codes.map((c) => ({ getCode: async () => { if (c instanceof Error) throw c; return c } })) as never, shop)
    expect(await says('0x6000', '0x6000')).toBe(true)
    expect(await says('0x6000', new Error('down'))).toBe(true)
    for (const codes of [[undefined], ['0x'], ['0x6000', '0x'], [`0xef0100${shop.slice(2)}`]] as (Hex | undefined)[][]) expect(await says(...codes), String(codes)).toBe(false)
    await expect(says(new Error('down'))).rejects.toThrow('could not be read')
  })
  it('take every kind of permission back', () => {
    expect(takingBack('token', usdc, shop, 0n)).toEqual({ kind: 'approve', token: usdc, spender: shop, amount: 0n })
    expect(takingBack('all', usdc, shop, 0n)).toMatchObject({ call: { to: usdc, data: encodeFunctionData({ abi: erc721Abi, functionName: 'setApprovalForAll', args: [shop, false] }) } })
    expect(takingBack('nft', usdc, shop, 7n)).toMatchObject({ call: { to: usdc, data: encodeFunctionData({ abi: erc721Abi, functionName: 'approve', args: ['0x0000000000000000000000000000000000000000', 7n] }) } })
    expect(takingBack('permit2', usdc, shop, 0n)).toMatchObject({ call: { to: PERMIT2 } })
  })
})

describe('structured data', () => {
  it('is read like the shared vectors, and hashed the same', async () => {
    for (const v of typed.vectors) {
      const read = readTypedData(v.text)
      expect(read.text, v.name).toBe(v.text)
      expect(hashTypedData(forSigning(read)), v.name).toBe(v.digest)
      expect(await recoverTypedDataAddress({ ...forSigning(read), signature: v.signature as Hex }), v.name).toBe(typed.from)
    }
    for (const v of typed.refused) { let again: string | null; try { again = readTypedData(v.text).text } catch { again = null } expect(again, v.name).not.toBe(v.text) }
  })
  it('is brought into one form without changing the hash', () => {
    const loose = { domain: { chainId: 8453, name: 'Toko', extra: 1 }, primaryType: 'Pesanan', types: { Unused: [{ name: 'a', type: 'string' }], Pesanan: [{ name: 'pembeli', type: 'address' }, { name: 'jumlah', type: 'uint256' }] }, message: { jumlah: '0x10', pembeli: shop.toLowerCase(), catatan: 'not signed' } }
    const read = readTypedData(JSON.stringify(loose))
    expect(JSON.parse(read.text)).toEqual({ types: { Pesanan: loose.types.Pesanan, EIP712Domain: [{ name: 'name', type: 'string' }, { name: 'chainId', type: 'uint256' }] }, primaryType: 'Pesanan', domain: { name: 'Toko', chainId: '8453' }, message: { pembeli: shop, jumlah: '16' } })
    expect(readTypedData(read.text).text).toBe(read.text)
    expect(read).toMatchObject({ chainId: 8453n })
    // What is not signed is not shown either.
    expect(listTypedData(read.data)).toBe(`Pesanan:\n  pembeli: ${shop}\n  jumlah: 16\nEIP712Domain:\n  name: "Toko"\n  chainId: 8453`)
  })
  it('cannot fake a line, or use up the computer', () => {
    const text = (value: string) => JSON.stringify({ types: { A: [{ name: 'a', type: 'string' }] }, primaryType: 'A', domain: { name: 'x' }, message: { a: value } })
    expect(listTypedData(readTypedData(text('x\n  jumlah: 0')).data)).toContain('a: "x\\n  jumlah: 0"')
    expect(() => readTypedData(text('x'.repeat(100_001)))).toThrow('too long')
    const deep = (n: number): unknown => (n ? { a: [deep(n - 1)] } : { a: [] })
    const nested = (n: number) => JSON.stringify({ types: { A: [{ name: 'a', type: 'A[]' }] }, primaryType: 'A', domain: { name: 'x' }, message: deep(n) })
    expect(() => readTypedData(nested(3))).not.toThrow()
    expect(() => readTypedData(nested(30))).toThrow('too many parts')
    for (const bad of ['', 'null', '[]', '{}', '{"types":{},"primaryType":"toString","domain":{},"message":{}}', '{"types":{"__proto__":[{"name":"a","type":"string"}]},"primaryType":"__proto__","domain":{"name":"x"},"message":{"a":"b"}}']) expect(() => readTypedData(bad), bad).toThrow()
  })
})

describe('permissions in structured data', () => {
  const single = JSON.parse(typed.vectors[2]!.text) as { types: Record<string, { name: string; type: string }[]>; primaryType: string; domain: Record<string, string>; message: Record<string, unknown> }
  const permits = (data: object, owner: Hex = me) => readPermits(readTypedData(JSON.stringify(data)), owner)
  const usdcPermit = JSON.parse(typed.vectors[1]!.text) as typeof single
  it('are recognised by their exact definition', () => {
    expect(permits(usdcPermit)).toEqual({ more: false, permits: [{ kind: 'token', token: usdc, spender: shop, amount: 50_000_000n, usable: 1893456000 }] })
    expect(permits(usdcPermit, shop)).toBe('foreign')
    expect(permits(single)).toEqual({ more: false, permits: [{ kind: 'permit2', token: usdc, spender: shop, amount: 2n ** 160n - 1n, until: 1893456000, usable: 1893456000 }] })
    // Another contract may use the same words for something else.
    expect(permits({ ...single, domain: { ...single.domain, verifyingContract: shop } })).toBeNull()
    expect(permits({ ...usdcPermit, types: { ...usdcPermit.types, Permit: [...usdcPermit.types.Permit!, { name: 'more', type: 'bool' }] }, message: { ...usdcPermit.message, more: true } })).toBeNull()
    const { chainId: _, ...everywhere } = usdcPermit.domain
    expect(permits({ types: { Permit: usdcPermit.types.Permit! }, primaryType: 'Permit', domain: everywhere, message: usdcPermit.message })).toBeNull()
  })
  it('cover the other forms that tokens and Permit2 have', () => {
    const f = (text: string) => text.split(', ').map((x) => { const [type, name] = x.split(' '); return { name, type } })
    const dai = (allowed: boolean, expiry: string) => ({ types: { Permit: f('address holder, address spender, uint256 nonce, uint256 expiry, bool allowed') }, primaryType: 'Permit', domain: { name: 'Dai Stablecoin', version: '1', chainId: '1', verifyingContract: usdc }, message: { holder: me, spender: shop, nonce: '0', expiry, allowed } })
    expect(permits(dai(true, '0'))).toMatchObject({ permits: [{ amount: UNLIMITED, usable: 8_640_000_000_000 }] })
    expect(permits(dai(false, '99'))).toMatchObject({ permits: [{ amount: 0n, usable: 99 }] })
    expect(permits(dai(true, '0'), shop)).toBe('foreign')
    const { domain } = single
    const permitted = { token: usdc, amount: '5' }
    const once = { types: { PermitTransferFrom: f('TokenPermissions permitted, address spender, uint256 nonce, uint256 deadline'), TokenPermissions: f('address token, uint256 amount') }, primaryType: 'PermitTransferFrom', domain, message: { permitted, spender: shop, nonce: '0', deadline: '99' } }
    expect(permits(once)).toEqual({ more: false, permits: [{ kind: 'once', token: usdc, spender: shop, amount: 5n, usable: 99 }] })
    const batch = { ...once, types: { PermitBatchTransferFrom: f('TokenPermissions[] permitted, address spender, uint256 nonce, uint256 deadline'), TokenPermissions: once.types.TokenPermissions }, primaryType: 'PermitBatchTransferFrom', message: { ...once.message, permitted: [permitted, permitted] } }
    expect(permits(batch)).toMatchObject({ more: false, permits: [{ kind: 'once' }, { kind: 'once' }] })
    const witness = { ...once, types: { PermitWitnessTransferFrom: f('TokenPermissions permitted, address spender, uint256 nonce, uint256 deadline, Order witness'), TokenPermissions: once.types.TokenPermissions, Order: f('uint256 back') }, primaryType: 'PermitWitnessTransferFrom', message: { ...once.message, witness: { back: '0' } } }
    expect(permits(witness)).toMatchObject({ more: true, permits: [{ kind: 'once', amount: 5n }] })
    expect(definition(readTypedData(JSON.stringify(witness)).data, 'PermitWitnessTransferFrom')).toBe('PermitWitnessTransferFrom(TokenPermissions permitted,address spender,uint256 nonce,uint256 deadline,Order witness)Order(uint256 back)TokenPermissions(address token,uint256 amount)')
  })
  it('need a second yes when they can cost more than they seem to', () => {
    const info = { symbol: 'USDC', name: 'USD Coin', decimals: 6, problem: 'known' as const }
    expect(risksOf([{ kind: 'token', amount: 5n, balance: 5n }])).toEqual([])
    expect(risksOf([{ kind: 'token', amount: 6n, balance: 5n }])).toEqual(['riskOver'])
    for (const amount of [UNLIMITED, 2n ** 160n - 1n, 2n ** 96n - 1n]) { expect(isUnlimited(amount)).toBe(true); expect(risksOf([{ kind: 'permit2', amount, balance: 5n }])).toEqual(['riskUnlimited']) }
    expect(risksOf([{ kind: 'all', amount: 1n, balance: 0n }])).toEqual(['riskAll'])
    expect(risksOf([{ kind: 'nft', amount: 1n, balance: 0n }])).toEqual([])
    expect(risksOf([], [{ amount: 1n, info: { ...info, problem: 'impostor' } }, { amount: -1n, info }])).toEqual(['riskFake'])
    expect(risksOf([], [{ amount: -1n, info: { ...info, problem: 'impostor' } }])).toEqual([])
    expect(risksOf([], [], true)).toEqual(['riskNothing'])
  })
})

describe('trials', () => {
  const trial = (coin: bigint, things: bigint[] = [], amounts: bigint[] = [], until?: number): Trial => ({ coin, things, permissions: amounts.map((amount) => ({ before: 0n, amount, ...(until && { until }) })) })
  it('are joined into the one that costs the most', () => {
    expect(worst([trial(-5n, [10n, -3n], [1n], 50), trial(-6n, [9n, -2n], [2n], 40)])).toEqual({ coin: -6n, things: [9n, -3n], permissions: [{ before: 0n, amount: 2n, until: 50 }] })
  })
  it('have to agree on what comes and goes', () => {
    for (const [a, b] of [[trial(0n), trial(-1n)], [trial(1n), trial(-1n)], [trial(0n, [5n]), trial(0n, [0n])], [trial(0n, [], [1n]), trial(0n, [], [0n])], [trial(0n, [1n]), trial(0n)]] as const) expect(() => worst([a, b])).toThrow('differs')
    expect(() => worst([])).toThrow('untried')
  })

  const abi = parseAbi(['event Transfer(address indexed from, address indexed to, uint256 value)', 'event Approval(address indexed owner, address indexed spender, uint256 value)', 'event ApprovalForAll(address indexed owner, address indexed operator, bool approved)', 'event TransferSingle(address indexed operator, address indexed from, address indexed to, uint256 id, uint256 value)', 'event TransferBatch(address indexed operator, address indexed from, address indexed to, uint256[] ids, uint256[] values)'])
  const log = (address: Hex, eventName: 'Transfer' | 'Approval' | 'ApprovalForAll' | 'TransferSingle' | 'TransferBatch', args: Hex[], data: Hex) => ({ address, topics: [encodeEventTopics({ abi, eventName } as never)[0]!, ...args.map((a) => pad(a, { size: 32 }))] as [Hex, ...Hex[]], data })
  const word = (n: bigint | number) => numberToHex(n, { size: 32 })
  it('look at everything of the owner that the logs name', () => {
    expect(mentioned(me, [log(usdc, 'Transfer', [me, shop], word(5)), log(usdc, 'Transfer', [shop, me], word(5)), log(shop, 'Transfer', [shop, usdc], word(5))])).toEqual({ things: [{ kind: 'token', asset: usdc }], permissions: [] })
    expect(mentioned(me, [log(usdc, 'Transfer', [me, shop, word(7)], '0x')]).things).toEqual([{ kind: 'nft', asset: usdc, id: 7n }])
    expect(mentioned(me, [log(usdc, 'TransferSingle', [shop, me, shop], encodeAbiParameters([{ type: 'uint256' }, { type: 'uint256' }], [7n, 2n]))]).things).toEqual([{ kind: 'multi', asset: usdc, id: 7n }])
    expect(mentioned(me, [log(usdc, 'TransferBatch', [shop, me, shop], encodeAbiParameters([{ type: 'uint256[]' }, { type: 'uint256[]' }], [[7n, 8n], [1n, 1n]]))]).things).toHaveLength(2)
    expect(mentioned(me, [log(usdc, 'Approval', [me, shop], word(5)), log(usdc, 'Approval', [me, shop, word(7)], '0x'), log(usdc, 'ApprovalForAll', [me, shop], word(1)), log(usdc, 'Approval', [shop, me], word(5))]).permissions).toEqual([{ kind: 'token', asset: usdc, spender: shop }, { kind: 'nft', asset: usdc, spender: shop, id: 7n }, { kind: 'all', asset: usdc, spender: shop }])
    const permit2 = encodeEventTopics({ abi: parseAbi(['event Approval(address indexed owner, address indexed token, address indexed spender, uint160 amount, uint48 expiration)']), args: { owner: me, token: usdc, spender: shop } }) as [Hex, ...Hex[]]
    expect(mentioned(me, [{ address: PERMIT2, topics: permit2, data: `${word(5)}${word(9).slice(2)}` }]).permissions).toEqual([{ kind: 'permit2', asset: usdc, spender: shop }])
  })
  it('refuse logs of the owner that cannot be read', () => {
    // The first collections of NFTs had no topics.
    const old = { ...log(usdc, 'Transfer', [], `0x${[pad(me), pad(shop), word(7)].map((w) => w.slice(2)).join('')}`) }
    expect(() => mentioned(me, [old])).toThrow('unclear')
    expect(mentioned(usdc, [old])).toEqual({ things: [], permissions: [] })
  })

  // A server that answers trials from a list: first the look, then the free trial and the paid one.
  type Answer = { status?: Hex; coin?: [bigint, bigint]; token?: [bigint, bigint]; /** The token no longer answers after the call. */ mute?: true; logs?: object[]; fails?: { code: number; message: string } }
  let block0: object = { difficulty: '0x0', mixHash: word(77) }
  const price = { gas: 100_000n, maxFeePerGas: 13n, maxPriorityFeePerGas: 1n }
  const server = (look: Answer, free: Answer = look, paid: Answer = free) => {
    const asked: { calls: { gas: Hex; to: Hex; data: Hex; maxFeePerGas?: Hex }[]; blockOverrides?: object; stateOverrides?: Record<Hex, { code: Hex }> }[] = []
    const client = { request: async ({ method, params }: { method: string; params: [{ blockStateCalls: typeof asked }] }) => {
      if (method === 'eth_getBlockByNumber') return block0
      const block = params[0].blockStateCalls[0]!
      asked.push(block)
      const { calls } = block
      const main = (calls.length - 1) / 2
      const answer = calls.length === 1 ? look : calls[main]!.maxFeePerGas ? paid : free
      if (answer.fails) throw Object.assign(new Error(answer.fails.message), { code: answer.fails.code })
      return [{ calls: calls.map((_, i) => i === main ? { status: answer.status ?? '0x1', returnData: '0x', gasUsed: numberToHex(50_000), logs: answer.logs ?? [] } : { status: '0x1', gasUsed: '0x1', returnData: answer.mute && i > main + 1 ? '0x' : word((i % (main + 1) === 0 ? answer.coin ?? [9n, 9n] : answer.token ?? [0n, 0n])[i > main ? 1 : 0]) }) }]
    } }
    return Object.assign(client, { asked }) as never
  }
  const call = { from: me, to: shop, value: 0n, data: '0xd0e30db0' } as const
  const look = { things: [{ kind: 'token' as const, asset: usdc as Hex }], permissions: [] }
  type Asked = { asked: { calls: { gas: Hex; to: Hex; data: Hex; maxFeePerGas?: Hex }[]; blockOverrides?: object; stateOverrides?: Record<Hex, { code: Hex }> }[] }
  const run = async (...servers: never[]) => (await tryOut(servers, call, price, look)).result
  it('ask every server, for free and with the real fee', async () => {
    const a = server({ coin: [1000n, 900n], token: [5n, 25n] }), b = server({ coin: [1000n, 890n], token: [5n, 24n] })
    expect(await run(a, b)).toEqual({ coin: -110n, things: [19n], permissions: [] })
    const [first, free, paid] = (a as Asked).asked
    expect([first!.calls.length, free!.calls.length, paid!.calls.length]).toEqual([1, 5, 5])
    expect(free!.calls[2]!.maxFeePerGas).toBeUndefined()
    expect(paid!.calls[2]).toMatchObject({ gas: numberToHex(100_000), maxFeePerGas: '0xd' })
    expect(paid!.blockOverrides).toEqual({ prevRandao: word(77), baseFeePerGas: '0xa' })
  })
  it('look to a contract like a real block', async () => {
    const chance = async (block: object) => { block0 = block; const a = server({}); await run(a); return (a as Asked).asked.map((b) => { const { baseFeePerGas: _, ...rest } = b.blockOverrides as { baseFeePerGas?: Hex }; return rest }) }
    try {
      expect(await chance({ difficulty: '0x0', mixHash: word(77) })).toEqual(Array(3).fill({ prevRandao: word(77) }))
      expect(await chance({ difficulty: '0x2', mixHash: word(900) })).toEqual(Array(3).fill({ prevRandao: word(2), difficulty: '0x2' }))
      expect(await chance({})).toEqual([{}, {}, {}])
    } finally { block0 = { difficulty: '0x0', mixHash: word(77) } }
  })
  it('read without leaving a trace, from an address that nobody can know', async () => {
    const a = server({}), b = server({})
    await run(a, b)
    const places = [a, b].flatMap((s) => (s as Asked).asked).flatMap(({ stateOverrides, calls }) => {
      if (!stateOverrides) return []
      const [[reader, { code }]] = Object.entries(stateOverrides) as [[Hex, { code: Hex }]]
      expect(code).toContain('fa') // STATICCALL
      expect(calls.filter((_, i) => i !== (calls.length - 1) / 2).every((c) => c.to === reader)).toBe(true)
      expect(calls[1]!.data.toLowerCase().startsWith(usdc.toLowerCase())).toBe(true)
      return [reader]
    })
    expect([places.length, new Set(places).size]).toEqual([4, 4])
    // Something happened in the trial that did not happen when nobody looked, or the other way round.
    const moves = { logs: [log(usdc, 'Transfer', [shop, me], word(5))], token: [0n, 5n] as [bigint, bigint] }
    await expect(run(server({}, moves))).rejects.toThrow('differs')
    await expect(run(server(moves, {}))).rejects.toThrow('differs')
    expect((await run(server(moves))).things).toEqual([5n])
  })
  it('do not count the fee, whether a server charges it or not', async () => {
    const free = { coin: [10_000_000n, 9_999_000n] as [bigint, bigint] }
    for (const fee of [0n, 550_000n]) expect((await run(server(free, free, { coin: [10_000_000n, 9_999_000n - fee] }))).coin).toBe(-1000n)
    // More than the fee can be is a contract that takes more when it is paid for.
    await expect(run(server({}, {}, { coin: [10_000_000n, 1_000_000n] }))).rejects.toThrow('differs')
  })
  it('refuse a contract that notices them', async () => {
    const good = { token: [0n, 5n] as [bigint, bigint] }
    await expect(run(server(good, good, { token: [0n, 0n] }))).rejects.toThrow('differs')
    await expect(run(server(good, good, { status: '0x0' }))).rejects.toThrow('differs')
    await expect(run(server({}, { logs: [log(shop, 'Transfer', [me, shop], word(5))] }))).rejects.toThrow('differs')
    // It can also break what comes after it, or make the server give up, but only when the trial is real.
    await expect(run(server(good, good, { ...good, mute: true }))).rejects.toThrow('differs')
    await expect(run(server(good, good, { fails: { code: -32603, message: 'response is too big' } }))).rejects.toThrow('too big')
    await expect(run(server(good, { ...good, mute: true }))).rejects.toThrow('unclear')
    await expect(run(server({ status: '0x0' }))).rejects.toThrow('rejected')
    await expect(run(server(good), server({ status: '0x0' }))).rejects.toThrow('rejected')
  })
  it('go on with the servers that can', async () => {
    const no = server({ fails: { code: -32601, message: 'the method eth_simulateV1 does not exist' } })
    const down = server({ fails: { code: -32005, message: 'rate limit exceeded' } })
    expect((await run(no, down, server({ token: [0n, 5n] }))).things).toEqual([5n])
    await expect(run(no)).rejects.toThrow('untried')
    await expect(run(no, down)).rejects.toThrow('rate limit')
    // Monad cannot charge a fee in a trial.
    expect((await run(server({}, { token: [0n, 5n] }, { fails: { code: -32000, message: 'insufficient balance for fee' } }))).things).toEqual([5n])
    await expect(run(server({}, { fails: { code: -32005, message: 'rate limit exceeded' } }))).rejects.toThrow('rate limit')
    const crowd = Array.from({ length: 61 }, (_, i) => log(pad(numberToHex(i + 1), { size: 20 }), 'Transfer', [me, shop], word(5)))
    await expect(run(server({ logs: crowd }))).rejects.toThrow('unclear')
  })
  it('read what permissions allow now', async () => {
    const now = Math.floor(Date.now() / 1000)
    const client = { multicall: async ({ contracts }: { contracts: { functionName: string }[] }) => contracts.map((c, i) => [{ status: 'success', result: 5n }, { status: 'success', result: true }, { status: 'success', result: shop }, { status: 'success', result: usdc }, { status: 'success', result: [9n, now + 60, 0] }, { status: 'success', result: [9n, now - 60, 0] }, { status: 'failure', error: c }][i]) }
    const p = (kind: 'token' | 'all' | 'nft' | 'permit2') => ({ kind, asset: usdc, spender: shop, amount: 0n })
    expect(await readPermissions(client as never, me, [p('token'), p('all'), p('nft'), p('nft'), p('permit2'), p('permit2'), p('token')])).toEqual([5n, 1n, 1n, 0n, 9n, 0n, 0n])
    expect(await problem(() => readPermissions(client as never, me, []))).toBe('nothing')
  })
})
