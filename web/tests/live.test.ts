// Reads the real networks. Runs only with KUNCIRA_LIVE=1, as in scripts/check.sh --online.
import { describe, expect, it } from 'vitest'
import { openChain, readBalances } from '../src/lib/chain'
import { connect } from '../src/lib/chain/evm/client'
import { cannot, chanceOf, simulate } from '../src/lib/chain/evm/simulate'
import { type Family, MULTICALL, NETWORKS } from '../src/lib/chain/networks'

// Well-known public addresses
const BIP84 = 'xpub6CatWdiZiodmUeTDp8LT5or8nmbKNcuyvz7WyksVFkKB4RHwCD3XyuvPEbvqAQY3rAPshWcMLoP2fMFMKHPJ4ZeZXYVUhLv1VMrjPC7PW6V' // of the example phrase in BIP-84
const OWNERS: Record<Family, string> = { evm: '0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045', tron: 'TNXoiAJ3dct8Fjg4M9fkLFh9S2v9TXc32G', solana: '5tzFkiKscXHK5ZXCGbXZxdw7gTjjD1mBwuoFbhUvuAi9', bitcoin: BIP84, 'bitcoin-testnet': BIP84, litecoin: BIP84, dogecoin: 'DH5yaieqoZN36fDVciNyRueRGvGLR3mr7L', 'dogecoin-testnet': 'nZVmfmUtKPmskB9Ds4P9GUJy9eYFqPKHqH', xrp: 'rEb8TK3gBgk5auZkwc6sHnwrGVJH8DuaLh', 'xrp-testnet': 'rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh', sui: '0x9679ea39e5d8689b02630e7a763860aca8c7fcf02eee68da3b09614136249b4d', 'sui-testnet': '0x9679ea39e5d8689b02630e7a763860aca8c7fcf02eee68da3b09614136249b4d', ton: 'UQAzWZa6nM5mJev91wGc7VCSfBoIsYRqKJpV78N8Add9-RKY', 'ton-testnet': 'UQAzWZa6nM5mJev91wGc7VCSfBoIsYRqKJpV78N8Add9-RKY' }

describe.runIf(process.env.KUNCIRA_LIVE === '1')('live networks', () => {
  it.each(NETWORKS.map((n) => [n.name, n] as const))('%s', { timeout: 40_000 }, async (_, network) => {
    const chain = await openChain(network)
    const owner = OWNERS[network.family]
    const holdings = await readBalances(chain, network, owner, [], openChain)
    expect(holdings).toHaveLength(network.tokens.length + 1)
    if (!network.testnet) for (const h of holdings) expect(h.price, h.symbol).toBeGreaterThan(0n)
    expect(await chain.outcome({ hash: network.family.startsWith('sui') ? network.genesis! : network.family === 'solana' ? '1'.repeat(64) : `${network.family === 'evm' ? '0x' : ''}${'12'.repeat(32)}`, time: Date.now(), owner })).toEqual({ status: 'pending' })
    const token = network.tokens[0]
    if (!token) return
    expect((await chain.lookup(token.address))?.problem).toBe('known')
    // On Sui, the name of a coin does not look like an address.
    expect(await chain.lookup(network.family.startsWith('sui') ? `${owner}::none::NONE` : owner)).toBeNull()
  })

  // A contract must not be able to tell a trial from a real block by its random number. This also runs the code for reading.
  it.each(NETWORKS.filter((n) => n.family === 'evm').map((n) => [n.name, n] as const))('a trial on %s looks real', { timeout: 40_000 }, async (_, network) => {
    const reader = '0x5a17e00000000000000000000000000000c0de01'
    const difficulty = '0x72425d9d' // getCurrentBlockDifficulty()
    const seen = await Promise.allSettled((await connect(network)).each.map(async (client) => {
      const chance = await chanceOf(client)
      const [answer] = await simulate(client, [{ from: '0x0000000000000000000000000000000000000001', to: reader, data: `${MULTICALL}${difficulty.slice(2)}` as `0x${string}` }], chance, 0n, reader)
      return [answer!.returnData, chance.prevRandao]
    }))
    for (const s of seen) if (s.status === 'fulfilled') expect(BigInt(s.value[0]!)).toBe(BigInt(s.value[1] ?? 0))
    // Avalanche has no trials, so calls are refused there.
    if (network.id === 'avalanche') for (const s of seen) expect(s.status === 'rejected' && cannot(s.reason)).toBe(true)
    else expect(seen.some((s) => s.status === 'fulfilled')).toBe(true)
  })
})
