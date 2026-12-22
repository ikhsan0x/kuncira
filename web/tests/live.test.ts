// Reads the real networks. Runs only with KUNCIRA_LIVE=1, as in scripts/check.sh --online.
import { describe, expect, it } from 'vitest'
import { lookupToken, readHoldings } from '../src/lib/chain/balances'
import { connect } from '../src/lib/chain/client'
import { NETWORKS } from '../src/lib/chain/networks'
import { readOutcome } from '../src/lib/chain/transfer'

const OWNER = '0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045' // a well-known public address

describe.runIf(process.env.KUNCIRA_LIVE === '1')('live networks', () => {
  it.each(NETWORKS.map((n) => [n.name, n] as const))('%s', { timeout: 40_000 }, async (_, network) => {
    const client = await connect(network)
    const holdings = await readHoldings(client, network, OWNER, [])
    expect(holdings).toHaveLength(network.tokens.length + 1)
    if (!network.testnet) for (const h of holdings) expect(h.price, h.symbol).toBeGreaterThan(0n)
    expect(await readOutcome(client, `0x${'12'.repeat(32)}`)).toEqual({ status: 'pending' })
    const token = network.tokens[0]!
    expect((await lookupToken(client, network, token.address))?.problem).toBe('known')
    expect(await lookupToken(client, network, OWNER)).toBeNull()
  })
})
