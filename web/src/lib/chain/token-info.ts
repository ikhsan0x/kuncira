// What a pasted token contract says about itself. Names are untrusted text.
import type { Network, Token } from './networks'
import type { Address, FoundToken } from './types'

const clean = (text: string, max: number) => text.normalize('NFKC').replace(/[\p{C}\p{Zl}\p{Zp}]/gu, '').trim().slice(0, max)
const like = (s: string) => s.toUpperCase().replace(/₮/g, 'T').replace(/[^A-Z0-9]/g, '')

export function describeToken(network: Network, address: Address, symbol: string, name: string, decimals: number, program?: string): FoundToken | null {
  const token: Token = { symbol: clean(symbol, 12), name: clean(name, 40) || clean(symbol, 12), decimals, address, usdFeed: null, custom: true, ...(program ? { program } : {}) }
  if (!token.symbol || !Number.isInteger(decimals) || decimals < 0 || decimals > 36) return null
  if (network.tokens.some((t) => t.address === address)) return { token, problem: 'known' }
  const taken = [network.native.symbol, ...network.tokens.map((t) => t.symbol), 'USDC', 'USDT', 'ETH'].map(like)
  return { token, problem: taken.includes(like(token.symbol)) ? 'impostor' : 'none' }
}
