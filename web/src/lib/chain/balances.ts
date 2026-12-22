import { type Address, erc20Abi, parseAbi, type PublicClient } from 'viem'
import { type AssetId, type Feed, MULTICALL, type Network, type Token } from './networks'

const feedAbi = parseAbi(['function latestRoundData() view returns (uint80, int256, uint256, uint256, uint80)'])
const balanceAbi = parseAbi(['function getEthBalance(address) view returns (uint256)', 'function balanceOf(address) view returns (uint256)'])

export type Holding = { network: Network; asset: AssetId; symbol: string; name: string; decimals: number; balance: bigint; price: bigint | null; custom?: boolean }

export async function readHoldings(client: PublicClient, network: Network, owner: Address, custom: Token[], now = Date.now()): Promise<Holding[]> {
  const tokens = [...network.tokens, ...custom]
  const feeds = [...new Map([network.native.usdFeed, ...tokens.map((t) => t.usdFeed)].filter((f): f is Feed => f !== null).map((f) => [f.address, f])).values()]
  const calls: { address: Address; functionName: 'getEthBalance' | 'balanceOf' }[] = [
    { address: MULTICALL, functionName: 'getEthBalance' },
    ...tokens.map((t) => ({ address: t.address, functionName: 'balanceOf' as const })),
  ]
  const [balances, rounds] = await Promise.all([
    client.multicall({ contracts: calls.map((c) => ({ ...c, abi: balanceAbi, args: [owner] as const })) }),
    feeds.length ? client.multicall({ contracts: feeds.map((f) => ({ address: f.address, abi: feedAbi, functionName: 'latestRoundData' }) as const) }) : [],
  ])
  const price = (feed: Feed | null): bigint | null => {
    const round = feed && rounds[feeds.findIndex((f) => f.address === feed.address)]
    if (!feed || round?.status !== 'success') return null
    const [, answer, , updatedAt] = round.result
    return answer > 0n && now / 1000 - Number(updatedAt) < feed.maxAgeSeconds ? answer : null
  }
  const [native, ...rest] = balances
  if (native?.status !== 'success') throw new Error('The balance could not be read')
  return [
    { network, asset: 'native', symbol: network.native.symbol, name: network.native.name, decimals: 18, balance: native.result, price: price(network.native.usdFeed) },
    ...tokens.map((t, i): Holding => {
      const r = rest[i]
      if (r?.status !== 'success' && !t.custom) throw new Error(`${t.symbol} could not be read`)
      return { network, asset: t.address, symbol: t.symbol, name: t.name, decimals: t.decimals, balance: r?.status === 'success' ? r.result : 0n, price: price(t.usdFeed), custom: t.custom }
    }),
  ]
}

const clean = (text: string, max: number) => text.normalize('NFKC').replace(/[\p{C}\p{Zl}\p{Zp}]/gu, '').trim().slice(0, max)
export type TokenProblem = 'none' | 'known' | 'impostor'

/** Reads a token contract the user pasted. Names are untrusted text. */
export async function lookupToken(client: PublicClient, network: Network, address: Address): Promise<{ token: Token; problem: TokenProblem } | null> {
  const [symbol, name, decimals, supply] = await client.multicall({
    contracts: (['symbol', 'name', 'decimals', 'totalSupply'] as const).map((functionName) => ({ address, abi: erc20Abi, functionName })),
  })
  if (symbol?.status !== 'success' || decimals?.status !== 'success' || supply?.status !== 'success') return null
  const places = Number(decimals.result)
  const token: Token = { symbol: clean(String(symbol.result), 12), name: clean(String(name?.status === 'success' ? name.result : symbol.result), 40), decimals: places, address, usdFeed: null, custom: true }
  if (!token.symbol || !Number.isInteger(places) || places > 36) return null
  if (network.tokens.some((t) => t.address === address)) return { token, problem: 'known' }
  const like = (s: string) => s.toUpperCase().replace(/₮/g, 'T').replace(/[^A-Z0-9]/g, '')
  const taken = [network.native.symbol, ...network.tokens.map((t) => t.symbol), 'USDC', 'USDT', 'ETH'].map(like)
  return { token, problem: taken.includes(like(token.symbol)) ? 'impostor' : 'none' }
}
