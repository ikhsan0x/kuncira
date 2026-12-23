import { describe, expect, it } from 'vitest'
import { type Check, checks, type Result, run } from '../src/live-test'
import { FAMILIES } from '../src/lib/vault/signers'

describe('the tests on the website', { timeout: 60_000 }, () => {
  it('all pass, and cover every kind of blockchain', async () => {
    const results: Result[] = []
    const end = await run((r) => results.push(r))
    expect(results.filter((r) => !r.ok)).toEqual([])
    expect(end).toEqual({ passed: results.length, total: results.length })
    const groups = new Set<string>(results.map((r) => r.group))
    for (const family of FAMILIES) expect(groups, family).toContain(family.replace('-testnet', ''))
    for (const group of groups) for (const kind of group === 'phrase' ? ['phrase', 'refusal'] : group === 'evm' ? ['address', 'signature'] : ['address', 'signature', 'refusal']) expect(results.some((r) => r.group === group && r.kind === kind), `${group} ${kind}`).toBe(true)
  })
  it('notice a wrong answer', async () => {
    // One changed letter in what the test data expects, for one check of each group and kind.
    const some = [...new Map(checks().map((c) => [`${c.group} ${c.kind}`, c])).values()]
    const wrong = some.map((c): Check => ({ ...c, expected: `${c.expected.slice(0, -1)}${c.expected.endsWith('a') ? 'b' : 'a'}` }))
    expect(await run(() => {}, wrong)).toEqual({ passed: 0, total: some.length })
    expect(await run(() => {}, [{ ...some[0]!, run: () => { throw new Error('broken') } }])).toEqual({ passed: 0, total: 1 })
  })
})
