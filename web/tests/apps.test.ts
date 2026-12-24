import { encodeFunctionData, erc20Abi, type Hex, stringToHex } from 'viem'
import { describe, expect, it } from 'vitest'
import { networkById } from '../src/lib/chain/networks'
import { hostOf, loginOf, nameOf, networkOf, readRequest, showHidden } from '../src/lib/dapp/requests'
import messages from '../../shared/test-vectors/messages.json'
import typed from '../../shared/test-vectors/typed-data.json'

const me = '0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266'
const other = '0x70997970C51812dc3A010C7d01b50e0d17dc79C8'
const base = networkById('base')!
const usdc = base.tokens.find((t) => t.symbol === 'USDC')!.address as Hex
const ask = (method: string, params?: unknown, chainId = 'eip155:8453') => readRequest({ chainId, method, params }, me)
const send = (transaction: object) => ask('eth_sendTransaction', [{ from: me, ...transaction }])
const code = (run: () => unknown) => { try { run() } catch (e) { return (e as { code?: number }).code } return 'nothing' }

describe('requests of apps', () => {
  it('reads messages', () => {
    expect(ask('personal_sign', [stringToHex('Halo'), me])).toEqual({ kind: 'message', message: '0x48616c6f', text: 'Halo' })
    expect(ask('personal_sign', ['0x48616C6F', me.toLowerCase()])).toMatchObject({ message: '0x48616c6f', text: 'Halo' })
    // Some apps send the text as it is, or the two in the other order.
    expect(ask('personal_sign', ['Halo', me])).toMatchObject({ message: '0x48616c6f', text: 'Halo' })
    expect(ask('personal_sign', [me, '0x48616c6f'])).toMatchObject({ message: '0x48616c6f' })
    // An address is a text as well.
    expect(ask('personal_sign', [me, me])).toMatchObject({ message: me.toLowerCase(), text: null })
    for (const v of messages.vectors) expect(ask('personal_sign', [v.message, me]), v.name).toMatchObject({ kind: 'message', message: v.message })
    expect(ask('personal_sign', ['0x00ff80fe', me])).toMatchObject({ text: null })
  })
  it('notices which website a message logs in to', () => {
    const login = messages.vectors.find((v) => v.name === 'a login')!
    expect(ask('personal_sign', [login.message, me])).toMatchObject({ login: 'app.example.com' })
    expect(loginOf('https://Bank.example wants you to sign in with your Ethereum account:\nnonsense')).toBe('bank.example')
    expect(loginOf('good.example@bank.example wants you to sign in with your Ethereum account:')).toBe('bank.example')
    expect(loginOf('Halo')).toBeUndefined()
    expect(hostOf('https://app.example.com/a?b')).toBe('app.example.com')
    expect(hostOf('nonsense')).toBeNull()
  })
  it('reads plain transfers', () => {
    expect(send({ to: other, value: '0x2386f26fc10000' })).toEqual({ kind: 'transfer', network: base, to: other, asset: 'native', amount: 10n ** 16n })
    expect(send({ to: other.toLowerCase(), value: '0x1', data: '0x', gas: '0xffffff', nonce: '0x9', maxFeePerGas: '0xffffffffff' })).toEqual({ kind: 'transfer', network: base, to: other, asset: 'native', amount: 1n })
    const data = encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [other, 5_000_000n] })
    // Nobody sends nothing, but that is for the next screen to explain.
    expect(send({ to: other })).toMatchObject({ kind: 'transfer', amount: 0n })
    for (const field of ['data', 'input']) expect(send({ to: usdc, [field]: data })).toEqual({ kind: 'transfer', network: base, to: other, asset: usdc, amount: 5_000_000n })
  })
  const call = (functionName: 'approve' | 'transferFrom' | 'transfer', args: unknown[]) => encodeFunctionData({ abi: erc20Abi, functionName, args } as never)
  it('reads permissions and other calls', () => {
    expect(send({ to: usdc, data: call('approve', [other, 5n]) })).toEqual({ kind: 'approve', network: base, token: usdc, spender: other, amount: 5n })
    expect(send({ to: usdc, data: call('transferFrom', [me, other, 1n]) })).toEqual({ kind: 'call', network: base, call: { to: usdc, value: 0n, data: call('transferFrom', [me, other, 1n]) } })
    // What the app says about gas is left out here as well.
    expect(send({ to: usdc.toLowerCase(), value: '0x5', input: '0xDEADBEEF', gas: '0xffffff' })).toEqual({ kind: 'call', network: base, call: { to: usdc, value: 5n, data: '0xdeadbeef' } })
  })
  it('reads structured data', () => {
    const permit = JSON.parse(typed.vectors[1]!.text) as { domain: object; message: object }
    const sign = (data: unknown, account: string = me) => ask('eth_signTypedData_v4', [account, data])
    expect(sign(typed.vectors[1]!.text)).toMatchObject({ kind: 'data', network: base, text: typed.vectors[1]!.text, more: false, permits: [{ kind: 'token', token: usdc, spender: other, amount: 50_000_000n }] })
    // Some apps give an object instead of a text.
    expect(sign(permit)).toMatchObject({ text: typed.vectors[1]!.text })
    expect(sign(typed.vectors[3]!.text)).toMatchObject({ kind: 'data', permits: [], more: true })
    expect(sign(typed.vectors[3]!.text)).not.toHaveProperty('chainId')
    expect(code(() => sign(typed.vectors[0]!.text))).toBe(-32602) // for another network
    expect(code(() => sign({ ...permit, message: { ...permit.message, owner: other } }))).toBe(4100)
    expect(code(() => sign(typed.vectors[1]!.text, other))).toBe(4100)
    for (const bad of [undefined, null, 5, '', '{}', 'text']) expect(code(() => sign(bad)), String(bad)).toBe(-32602)
  })
  it('does not approve anything else, and says so', () => {
    const plain = call('transfer', [other, 1n])
    for (const [name, transaction] of Object.entries({
      'a permission with more behind it': { to: usdc, data: `${call('approve', [other, 1n])}00` },
      'a permission that pays': { to: usdc, data: call('approve', [other, 1n]), value: '0x1' },
      'too little data': { to: usdc, data: '0xdead' },
      'the own account': { to: me, data: '0xdeadbeef' },
      'more behind it': { to: usdc, data: `${plain}00` },
      'a token and ether': { to: usdc, data: plain, value: '0x1' },
      'a new contract': { data: '0x6000' },
      'the whole account': { to: me, value: '0x1', authorizationList: [{}] },
      'nobody gets it': { to: usdc, data: call('transfer', ['0x0000000000000000000000000000000000000000', 1n]) },
    })) expect(send(transaction), name).toEqual({ kind: 'unsupported', method: 'eth_sendTransaction' })
    expect(ask('wallet_sendCalls', [{}])).toEqual({ kind: 'unsupported', method: 'wallet_sendCalls' })
  })
  it('refuses methods that would hide what they do', () => {
    for (const method of ['eth_sign', 'eth_signTransaction', 'eth_signTypedData', 'wallet_addEthereumChain', 'toString', '__proto__', '']) expect(code(() => ask(method, [me, '0x00'])), method).toBe(4200)
  })
  it('refuses other accounts, networks and broken requests', () => {
    expect(code(() => ask('personal_sign', ['0x00', other]))).toBe(4100)
    expect(code(() => ask('personal_sign', ['0x00']))).toBe(4100)
    expect(code(() => ask('personal_sign', [5, me]))).toBe(-32602)
    expect(code(() => ask('eth_sendTransaction', [{ from: other, to: other, value: '0x1' }]))).toBe(4100)
    expect(code(() => ask('eth_sendTransaction', [{ to: other, value: '0x1' }]))).toBe(4100)
    for (const chain of ['eip155:5', 'eip155:08453', 'solana:5eykt4UsFv8P8NJdTREpY1vzqKqZKvdp', 'eip155:', '']) expect(code(() => ask('personal_sign', ['0x00', me], chain)), chain).toBe(4100)
    const bad = [{ to: other, value: '1' }, { to: other, value: 5 }, { to: `${other}0`, value: '0x1' }, { to: '0x0000000000000000000000000000000000000000', value: '0x1' }, { to: other.replace('C', 'c'), value: '0x1' }, { to: usdc, data: '0xabc' }, { to: usdc, data: '0x00', input: '0x01' }, { to: other, value: '0x1', chainId: '0x1' }]
    for (const transaction of bad) expect(code(() => send(transaction)), JSON.stringify(transaction)).toBe(-32602)
    for (const params of [undefined, null, [], [null], ['x'], {}]) expect(code(() => ask('eth_sendTransaction', params))).toBe(-32602)
  })
  it('knows only its own EVM networks', () => {
    expect(networkOf('eip155:8453')).toBe(base)
    // Other families have numbers too, which apps must not reach.
    for (const id of ['tron', 'solana', 'bitcoin']) expect(networkOf(`eip155:${networkById(id)!.chainId}`), id).toBeUndefined()
  })
  it('shows characters that would hide something', () => {
    expect(showHidden('Kirim\n\t1 ETH 🔑 é 漢')).toBe('Kirim\n\t1 ETH 🔑 é 漢')
    expect(showHidden('pay\u202Eeno\u200Byap\u0000')).toBe('pay⟨U+202E⟩eno⟨U+200B⟩yap⟨U+0000⟩')
    expect(showHidden('👩‍💻 a\u200Db')).toBe('👩‍💻 a⟨U+200D⟩b')
    expect(nameOf('  Toko \n Kopi\u202E ')).toBe('Toko Kopi⟨U+202E⟩')
    expect(nameOf('x'.repeat(500))).toHaveLength(60)
  })
})
