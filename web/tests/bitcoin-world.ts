// A wallet, a node and two servers for the tests of Bitcoin and of the networks that work like it.
import { mnemonicToSeedSync } from '@scure/bip39'
import { afterAll, afterEach, beforeAll, vi } from 'vitest'
import { BitcoinNode, Core } from '../e2e/bitcoin'
import { forgetAccounts, KINDS } from '../src/lib/chain'
import { bitcoinServers, openBitcoin } from '../src/lib/chain/bitcoin/chain'
import { BITCOIN, LITECOIN } from '../src/lib/chain/bitcoin/coin'
import { networkById } from '../src/lib/chain/networks'
import type { TransferRequest } from '../src/lib/chain/types'
import { newMnemonic } from '../src/lib/vault/entropy'
import { SIGNERS } from '../src/lib/vault/signers'

/** Can replace any answer, to play a dishonest or broken server. */
export type Change = (path: string, answer: { status: number; body: string }, host: string) => { status: number; body: string } | Error

/** With the path of a node's `program`, real software checks every transfer too. */
export function worldsOf(id: 'bitcoin' | 'litecoin', program?: string) {
  const [network, kind, signer, coin] = [networkById(id)!, KINDS[id], SIGNERS[id], id === 'bitcoin' ? BITCOIN : LITECOIN]
  const [realFetch, now] = [globalThis.fetch, Date.now]
  let core: Core | undefined
  let worlds = 0
  beforeAll(async () => { if (program) core = await Core.start(program, id === 'bitcoin' ? 18600 : 18602) }, 60_000)
  afterAll(async () => { await core?.stop() })
  afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); forgetAccounts() })

  /** A new wallet and two servers of one network. A server whose name begins with "book" speaks like Blockbook. */
  function world(change: Change = (_, a) => a, hosts = ['a.example', 'b.example']) {
    const node = new BitcoinNode(id, core)
    const asked: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: string, init: RequestInit) => {
      if (input.startsWith('http://127.0.0.1')) return realFetch(input, init)
      const url = new URL(input)
      const path = url.pathname.replace(/^\/w\d+(\/api\/v2)?/, '')
      asked.push(`${url.host}${path}`)
      const answer = change(path, await (url.host.startsWith('book') ? node.answerBook(path, url.searchParams, init.body as string | undefined) : node.answer(path, url.searchParams, init.body as string | undefined)), url.host)
      if (answer instanceof Error) throw answer
      return new Response(answer.body, { status: answer.status })
    }))
    const number = ++worlds
    const chain = openBitcoin(coin, network, bitcoinServers(network, hosts.map((h) => `https://${h}/w${number}${h.startsWith('book') ? '/api/v2' : ''}`)))
    const seed = mnemonicToSeedSync(newMnemonic(12))
    const [mine, other] = signer.addresses(seed, 2) as [string, string]
    const at = (index: number, who = mine) => kind.receive!(who, index)
    const balance = async () => (await chain.holdings(mine, []))[0]!.balance
    const prepare = async (change: Partial<TransferRequest> = {}) => { const [native] = await chain.holdings(mine, []); return chain.prepare({ from: mine, to: at(0, other), holding: native!, native: native!, amount: 50_000n, ...change }) }
    const send = async (prepared: Awaited<ReturnType<typeof prepare>>) => {
      const signed = await signer.sign(seed, 0, prepared.unsigned)
      const hash = await kind.verify(prepared.unsigned, signed, mine)
      await chain.broadcast(signed)
      return { hash, signed }
    }
    return { node, chain, asked, mine, other, at, balance, prepare, send }
  }
  /** Moves the clock, so that what was read a moment ago is read again. */
  const tick = (ms: number) => vi.spyOn(Date, 'now').mockImplementation(() => now() + ms)
  return { world, tick }
}
