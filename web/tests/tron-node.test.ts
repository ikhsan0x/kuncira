// Real transfers on a private TRON network. Runs only with KUNCIRA_TRON_NODE, see docs/tron-node.md.
import { type Hex, sha256 } from 'viem'
import { privateKeyToAddress, sign } from 'viem/accounts'
import { describe, expect, it } from 'vitest'
import { openChain } from '../src/lib/chain'
import { type Network, networkById } from '../src/lib/chain/networks'
import { tron } from '../src/lib/chain/tron'
import { fromEvm } from '../src/lib/chain/tron/address'
import { attachSignature } from '../src/lib/chain/tron/transaction'
import type { Chain, Outcome } from '../src/lib/chain/types'
import { newMnemonic } from '../src/lib/vault/entropy'
import type { VaultRecord } from '../src/lib/vault/seal'
import { Vault, type VaultStore } from '../src/lib/vault/vault'

const { KUNCIRA_TRON_NODE: url, KUNCIRA_TRON_KEY: key, KUNCIRA_TRON_TOKEN: token } = process.env
const TRX = 1_000_000n
const memory = (): VaultStore => { let kept: VaultRecord | undefined; return { read: async () => kept, write: async (r) => { kept = r }, clear: async () => { kept = undefined } } }

describe.runIf(url)('private TRON network', () => {
  it('activates an address, and sends TRX and tokens down to zero', { timeout: 150_000 }, async () => {
    const { blockID } = (await (await fetch(`${url}/wallet/getblockbynum`, { method: 'POST', body: '{"num":0}' })).json()) as { blockID: string }
    const main = networkById('tron')!
    const network: Network = { ...main, id: 'private', chainId: Number.parseInt(blockID.slice(-8), 16), rpc: [url!], history: undefined, tokens: [{ ...main.tokens[0]!, address: token! }] }
    await expect(openChain({ ...network, id: 'wrong', chainId: 1 }, url)).rejects.toThrow('Not TRON')
    const chain: Chain = await openChain(network)
    const done = async (hash: string) => { for (;;) { const o = await chain.outcome({ hash, time: 0 }); if (o.status !== 'pending') return o as Exclude<Outcome, { status: 'pending' }>; await new Promise((r) => setTimeout(r, 700)) } }
    const send = async (from: string, to: string, asset: 'native' | 'token', amount: bigint | 'all', signer: (unsigned: string) => Promise<string>) => {
      const [native, coins] = await chain.holdings(from, [])
      const prepared = await chain.prepare({ from, to, holding: asset === 'native' ? native! : coins!, native: native!, amount })
      const signed = await signer(prepared.unsigned)
      const hash = await tron.verify(prepared.unsigned, signed, from)
      await chain.broadcast(signed)
      await chain.broadcast(signed) // sending the same transaction twice does no harm
      const outcome = await done(hash)
      const left = (await chain.holdings(from, []))[0]!.balance
      expect(left, 'the network took exactly what it reports').toBe(native!.balance - outcome.fee - (asset === 'native' ? prepared.transfer.amount : 0n))
      return { ...outcome, maxFee: prepared.maxFee, notes: prepared.notes }
    }
    const bank = fromEvm(privateKeyToAddress(key as Hex))
    const pay = (to: string, asset: 'native' | 'token', amount: bigint) => send(bank, to, asset, amount, async (u) => attachSignature(u as Hex, await sign({ hash: sha256(u as Hex), privateKey: key as Hex, to: 'hex' })))

    const vault = new Vault(memory())
    await vault.create(newMnemonic(12), 'a long enough password', {})
    const [me, friend, third] = vault.addresses(3).map((a) => a.tron)
    const mine = (unsigned: string) => vault.sign('tron', 0, unsigned)
    expect((await chain.holdings(me!, [])).map((h) => h.balance)).toEqual([0n, 0n])

    expect(await pay(me!, 'native', 100n * TRX)).toEqual({ status: 'success', fee: 1_100_000n, maxFee: 1_100_000n, notes: ['activation'] })
    expect(await pay(me!, 'token', 250n * TRX)).toMatchObject({ status: 'success', notes: ['first-token'] })
    expect((await chain.holdings(me!, [])).map((h) => h.balance)).toEqual([100n * TRX, 250n * TRX])
    expect(await chain.lookup(token!)).toMatchObject({ problem: 'known', token: { symbol: 'USDT', decimals: 6 } })
    expect(await chain.lookup(me!)).toBeNull()

    expect(await send(me!, friend!, 'native', 5n * TRX, mine)).toEqual({ status: 'success', fee: 1_100_000n, maxFee: 1_100_000n, notes: ['activation'] })
    expect(await send(me!, friend!, 'native', 5n * TRX, mine)).toEqual({ status: 'success', fee: 0n, maxFee: 0n, notes: [] })
    const first = await send(me!, friend!, 'token', 100n * TRX, mine)
    expect(first).toMatchObject({ status: 'success', notes: ['first-token'] })
    expect(first.fee).toBeGreaterThan(0n)
    expect(first.fee).toBeLessThanOrEqual(first.maxFee)
    expect(first.maxFee).toBeLessThan((first.fee * 13n) / 10n)
    expect(await send(me!, third!, 'token', 'all', mine)).toMatchObject({ status: 'success' })
    expect(await send(me!, friend!, 'native', 'all', mine)).toMatchObject({ status: 'success' })
    expect((await chain.holdings(me!, [])).map((h) => h.balance)).toEqual([0n, 0n])
    expect((await chain.holdings(third!, [])).map((h) => h.balance)).toEqual([0n, 150n * TRX])
    const [native] = await chain.holdings(bank, [])
    await expect(chain.prepare({ from: bank, to: token!, holding: native!, native: native!, amount: TRX })).rejects.toMatchObject({ problem: 'contract' })
  })
})
