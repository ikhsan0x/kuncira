// Transfers read from the transactions themselves. Free servers keep only the last days, so the app remembers what it has seen.
import type { Network, Token } from '../networks'
import { type Json, whole } from '../servers'
import type { Address, HistoryItem, HistoryPage } from '../types'
import type { Call } from './chain'

type Box = Token & { account: Address }
const [PER_ADDRESS, MOST] = [15, 25]
const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const list = (value: unknown): unknown[] => (Array.isArray(value) ? value : [])

/** Finds the plain transfers in one transaction. Amounts of the same coin in the same direction are added up. */
export function readTransaction(network: Network, owner: Address, hash: string, transaction: Json, tokens: Token[]): { items: HistoryItem[]; hidden: number } {
  const meta = object(transaction.meta)
  const message = object(object(transaction.transaction).message)
  const keys = list(message.accountKeys).map((k) => String(object(k).pubkey))
  const boxes = new Map([...list(meta.preTokenBalances), ...list(meta.postTokenBalances)].map(object).map((b) => [keys[Number(b.accountIndex)] ?? '', { mint: String(b.mint), owner: String(b.owner) }]))
  const known = new Map(tokens.map((t) => [t.address, t]))
  const failed = meta.err !== null
  const sums = new Map<string, HistoryItem & { sum: bigint; dust: bigint }>()
  let hidden = 0
  const steps = [...list(message.instructions), ...list(meta.innerInstructions).flatMap((i) => list(object(i).instructions))].map(object)
  for (const step of steps) {
    const { type, info: raw } = object(step.parsed)
    const info = object(raw)
    const [source, target] = [String(info.source), String(info.destination)]
    let from: string, to: string, amount: bigint, asset: string, coin: { symbol: string; decimals: number; dust: bigint }
    if (step.program === 'system' && type === 'transfer') {
      if (boxes.has(target)) continue // the deposit of a token account
      ;[from, to, amount, asset] = [source, target, whole(info.lamports), 'native']
      coin = { ...network.native, dust: 100_000n }
    } else if (['spl-token', 'spl-token-2022'].includes(String(step.program)) && (type === 'transfer' || type === 'transferChecked')) {
      const [a, b] = [boxes.get(source), boxes.get(target)]
      if (!a || !b || (a.owner !== owner && b.owner !== owner)) continue
      const token = known.get(b.mint)
      if (!token) { hidden++; continue }
      ;[from, to, amount, asset] = [a.owner, b.owner, whole(type === 'transfer' ? info.amount : object(info.tokenAmount).amount), b.mint]
      coin = { symbol: token.symbol, decimals: token.decimals, dust: token.custom ? 1n : 10n ** BigInt(Math.max(0, token.decimals - 2)) }
    } else continue
    if ((from !== owner && to !== owner) || (failed && from !== owner)) continue
    const direction = from === to ? 'self' : from === owner ? 'out' : 'in'
    const key = `${asset} ${direction}`
    const item = sums.get(key) ?? { hash, networkId: network.id, direction, other: from === owner ? to : from, asset, symbol: coin.symbol, decimals: coin.decimals, amount: '', time: Number(whole(transaction.blockTime)) * 1000, status: failed ? 'failed' : 'success', sum: 0n, dust: coin.dust }
    item.sum += amount
    sums.set(key, item)
  }
  const items: HistoryItem[] = []
  for (const { sum, dust, ...item } of sums.values()) if (sum === 0n || (item.direction === 'in' && sum < dust)) hidden++; else items.push({ ...item, amount: sum.toString() })
  return { items, hidden }
}

export async function readHistory(servers: Call[], network: Network, owner: Address, boxes: Box[]): Promise<HistoryPage> {
  const found = new Map<string, number>()
  let answered = 0
  await Promise.all(servers.flatMap((call) => [owner, ...boxes.map((b) => b.account)].map(async (address) => {
    try {
      for (const row of list(await call('getSignaturesForAddress', address, { limit: PER_ADDRESS, commitment: 'confirmed' })).map(object)) found.set(String(row.signature), Number(row.slot))
      answered++
    } catch { /* another server may know */ }
  })))
  if (!answered) return { items: [], hidden: 0, problem: 'offline' }
  const page: HistoryPage = { items: [], hidden: 0 }
  const waiting = [...found].sort((a, b) => b[1] - a[1]).slice(0, MOST).map(([hash]) => hash)
  const worker = async () => {
    for (let hash = waiting.shift(); hash; hash = waiting.shift()) {
      for (const call of servers) {
        const transaction = await call('getTransaction', hash, { encoding: 'jsonParsed', maxSupportedTransactionVersion: 1, commitment: 'confirmed' }).catch(() => null)
        if (!transaction) continue
        try {
          const { items, hidden } = readTransaction(network, owner, hash, object(transaction), boxes)
          page.items.push(...items)
          page.hidden += hidden
        } catch { /* a transaction that makes no sense is left out */ }
        break
      }
    }
  }
  await Promise.all(Array.from({ length: 4 }, worker))
  return page
}
