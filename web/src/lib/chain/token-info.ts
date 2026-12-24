// What a pasted token contract says about itself. Names are untrusted text.
import type { Network, Token } from './networks'
import type { Address, FoundToken } from './types'

/** Without characters that hide something, and not longer than a name should be. */
export const tidy = (text: string, max: number) => text.normalize('NFKC').replace(/[\p{C}\p{Zl}\p{Zp}]/gu, '').trim().slice(0, max)
/** Letters of other alphabets that look like Latin ones. */
const TWINS = new Map([...'АВСЕНІЈКМОРЅТУХՍΑΒΕΖΗΙΚΜΝΟΡΤΥΧϹ₮'].map((letter, i) => [letter, 'ABCEHIJKMOPSTYXUABEZHIKMNOPTYXCT'[i]!]))
/** What a name looks like at a glance. Letters that are not known here become a question mark. */
const like = (s: string) => [...s.normalize('NFKD').toUpperCase().replace(/\p{M}/gu, '')].map((c) => TWINS.get(c) ?? c).join('').replace(/[^\p{L}\p{N}]/gu, '').replace(/[^A-Z0-9]/g, '?')
/** Whether a name could pass for an official coin. After an amount, "000 USDC" would read like a thousand times as much. */
export function imitates(network: Network, name: string): boolean {
  const text = like(name).replace(/^[\d?]+(?=[A-Z])/, (start) => start.replace(/\d/g, ''))
  const official = [network.native.symbol, ...network.tokens.map((t) => t.symbol), 'USDC', 'USDT', 'ETH'].map(like)
  return official.some((o) => o.length === text.length && [...text].every((c, i) => c === o[i] || c === '?') && text.replace(/\?/g, '').length * 2 >= o.length)
}

export function describeToken(network: Network, address: Address, symbol: string, name: string, decimals: number, program?: string): FoundToken | null {
  const token: Token = { symbol: tidy(symbol, 12), name: tidy(name, 40) || tidy(symbol, 12), decimals, address, usdFeed: null, custom: true, ...(program ? { program } : {}) }
  if (!token.symbol || !Number.isInteger(decimals) || decimals < 0 || decimals > 36) return null
  if (network.tokens.some((t) => t.address === address)) return { token, problem: 'known' }
  return { token, problem: imitates(network, token.symbol) ? 'impostor' : 'none' }
}
