// Full history from Etherscan, with the user's own API key. Off by default, because Etherscan then sees the address.
import { type Address, getAddress, type Hex, isAddress, isHash } from 'viem'
import type { AssetId, Network, Token } from './networks'

export type HistoryItem = {
  hash: Hex; networkId: string; direction: 'in' | 'out' | 'self'; other: Address; asset: AssetId; symbol: string; decimals: number; amount: string; time: number; status: 'pending' | 'success' | 'failed'; fee?: string
}
export type HistoryProblem = 'key' | 'plan' | 'limit' | 'offline'
export type HistoryPage = { items: HistoryItem[]; hidden: number; problem?: HistoryProblem }
type Row = Record<string, unknown>

const API = 'https://api.etherscan.io/v2/api'
const text = (row: Row, key: string) => (typeof row[key] === 'string' ? (row[key] as string) : '')
const whole = (s: string) => (/^\d{1,78}$/.test(s) ? s : null)

async function ask(network: Network, action: 'txlist' | 'tokentx', address: Address, apikey: string, fetcher: typeof fetch): Promise<Row[] | HistoryProblem> {
  const query = new URLSearchParams({ chainid: String(network.chainId), module: 'account', action, address, page: '1', offset: '50', sort: 'desc', apikey })
  let body: { status?: string; message?: string; result?: unknown }
  try { body = await (await fetcher(`${API}?${query}`, { signal: AbortSignal.timeout(15_000), referrerPolicy: 'no-referrer', credentials: 'omit' })).json() } catch { return 'offline' }
  if (Array.isArray(body.result)) return body.result as Row[]
  const reason = `${body.message} ${body.result}`
  if (/not supported for this chain|upgrade your api plan/i.test(reason)) return 'plan'
  if (/invalid api key|missing/i.test(reason)) return 'key'
  if (/rate limit|max calls/i.test(reason)) return 'limit'
  return 'offline'
}

/** Keeps only transfers of coins the wallet knows. Unknown tokens and empty transfers are the usual vehicle for scams. */
export function readRows(network: Network, owner: Address, native: Row[], transfers: Row[], custom: Token[]): HistoryPage {
  const known = new Map([...network.tokens, ...custom].map((t) => [t.address.toLowerCase(), t]))
  const items: HistoryItem[] = []
  let hidden = 0
  const add = (row: Row, asset: AssetId, symbol: string, decimals: number, status: HistoryItem['status']) => {
    const [hash, from, to, amount, time] = [text(row, 'hash'), text(row, 'from'), text(row, 'to'), whole(text(row, 'value')), whole(text(row, 'timeStamp'))]
    if (!isHash(hash) || !isAddress(from, { strict: false }) || !isAddress(to, { strict: false }) || !amount || !time) return
    const [mine, theirs] = [from.toLowerCase() === owner.toLowerCase(), to.toLowerCase() === owner.toLowerCase()]
    if (!mine && !theirs) return
    if (amount === '0' && status === 'success') { hidden++; return }
    items.push({ hash, networkId: network.id, direction: mine && theirs ? 'self' : mine ? 'out' : 'in', other: getAddress(mine ? to : from), asset, symbol, decimals, amount, time: Number(time) * 1000, status })
  }
  for (const row of native) {
    const call = text(row, 'input')
    if (call && call !== '0x' && text(row, 'value') === '0') continue // contract calls appear as token transfers
    add(row, 'native', network.native.symbol, 18, text(row, 'isError') === '1' ? 'failed' : 'success')
  }
  for (const row of transfers) {
    const token = known.get(text(row, 'contractAddress').toLowerCase())
    if (token) add(row, token.address, token.symbol, token.decimals, 'success')
    else hidden++
  }
  return { items, hidden }
}

export async function fetchHistory(network: Network, owner: Address, apikey: string, custom: Token[], fetcher: typeof fetch = fetch): Promise<HistoryPage> {
  const native = await ask(network, 'txlist', owner, apikey, fetcher)
  if (!Array.isArray(native)) return { items: [], hidden: 0, problem: native }
  const transfers = await ask(network, 'tokentx', owner, apikey, fetcher)
  if (!Array.isArray(transfers)) return { ...readRows(network, owner, native, [], custom), problem: transfers }
  return readRows(network, owner, native, transfers, custom)
}

/** Joins what this device sent with what Etherscan knows, newest first. */
export function mergeHistory(sent: HistoryItem[], fetched: HistoryItem[]): HistoryItem[] {
  const id = (i: HistoryItem) => `${i.networkId} ${i.hash} ${i.asset.toLowerCase()} ${i.direction}`
  const all = new Map(fetched.map((i) => [id(i), i]))
  for (const i of sent) all.set(id(i), i.status === 'pending' && all.has(id(i)) ? all.get(id(i))! : i)
  return [...all.values()].sort((a, b) => b.time - a.time)
}
