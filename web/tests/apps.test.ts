import { encodeFunctionData, erc20Abi, type Hex, stringToHex } from 'viem'
import { describe, expect, it } from 'vitest'
import { networkById } from '../src/lib/chain/networks'
import { hostOf, loginOf, nameOf, networkOf, readRequest, showHidden } from '../src/lib/dapp/requests'
import messages from '../../shared/test-vectors/messages.json'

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
  it('does not approve anything else, and says so', () => {
    const call = (functionName: 'approve' | 'transferFrom' | 'transfer', args: unknown[]) => encodeFunctionData({ abi: erc20Abi, functionName, args } as never)
    const plain = call('transfer', [other, 1n])
    for (const [name, transaction] of Object.entries({
      approve: { to: usdc, data: call('approve', [other, 2n ** 256n - 1n]) },
      transferFrom: { to: usdc, data: call('transferFrom', [me, other, 1n]) },
      unknown: { to: usdc, data: '0xdeadbeef' },
      'more behind it': { to: usdc, data: `${plain}00` },
      'a token and ether': { to: usdc, data: plain, value: '0x1' },
      'a new contract': { data: '0x6000' },
      'the whole account': { to: me, value: '0x1', authorizationList: [{}] },
      'nobody gets it': { to: usdc, data: call('transfer', ['0x0000000000000000000000000000000000000000', 1n]) },
    })) expect(send(transaction), name).toEqual({ kind: 'unsupported', method: 'eth_sendTransaction' })
    expect(ask('eth_signTypedData_v4', [me, '{}'])).toEqual({ kind: 'unsupported', method: 'eth_signTypedData_v4' })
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
