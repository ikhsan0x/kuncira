// The list of transfers from TronGrid. Nodes themselves cannot list the transactions of an address.
import type { Network, Token } from '../networks'
import { type Json, type Servers, whole } from '../servers'
import type { Address, HistoryItem, HistoryPage } from '../types'
import { checkTron, fromBytes } from './address'
import { type Hex, hexToBytes } from 'viem'

const list = (answer: Json) => { if (!Array.isArray(answer.data)) throw new Error('Expected a list'); return answer.data as Json[] }
const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const fromHex = (value: unknown) => { try { return fromBytes(hexToBytes(`0x${value}` as Hex)) } catch { return undefined } }
const known = (value: unknown) => checkTron(String(value)).address

/** Keeps only transfers of coins the wallet knows. Unknown tokens and tiny amounts are the usual vehicle for scams. */
export function readRows(network: Network, owner: Address, native: Json[], transfers: Json[], custom: Token[]): HistoryPage {
  const tokens = new Map([...network.tokens, ...custom].map((t) => [t.address, t]))
  const items: HistoryItem[] = []
  let hidden = 0
  const add = (hash: unknown, from: Address | undefined, to: Address | undefined, amount: unknown, time: unknown, asset: string, symbol: string, decimals: number, status: HistoryItem['status'], dust: bigint) => {
    if (!from || !to || (from !== owner && to !== owner) || !/^[0-9a-f]{64}$/.test(String(hash))) return
    let value: bigint, when: number
    try { [value, when] = [whole(amount), Number(whole(time))] } catch { return }
    if (value === 0n || (from !== owner && value < dust)) { hidden++; return }
    items.push({ hash: String(hash), networkId: network.id, direction: from === to ? 'self' : from === owner ? 'out' : 'in', other: from === owner ? to : from, asset, symbol, decimals, amount: value.toString(), time: when, status })
  }
  for (const row of native) {
    const [contract] = (object(row.raw_data).contract as Json[] | undefined) ?? []
    if (contract?.type !== 'TransferContract') continue // contract calls appear as token transfers
    const { owner_address, to_address, amount } = object(object(contract.parameter).value)
    const [result] = (row.ret as Json[] | undefined) ?? []
    add(row.txID, fromHex(owner_address), fromHex(to_address), amount, row.block_timestamp, 'native', network.native.symbol, network.native.decimals, result?.contractRet === 'SUCCESS' ? 'success' : 'failed', 10_000n)
  }
  for (const row of transfers) {
    if (row.type !== 'Transfer') continue
    const token = tokens.get(String(object(row.token_info).address))
    if (token) add(row.transaction_id, known(row.from), known(row.to), row.value, row.block_timestamp, token.address, token.symbol, token.decimals, 'success', token.custom ? 1n : 10n ** BigInt(Math.max(0, token.decimals - 2)))
    else hidden++
  }
  return { items, hidden }
}

export async function readHistory(servers: Servers, network: Network, owner: Address, custom: Token[]): Promise<HistoryPage> {
  const ask = async (path: string) => {
    const get = () => servers.ask(`/v1/accounts/${owner}/${path}?limit=50`).then(list)
    // Without an API key, the server pauses for five seconds after a few questions.
    return get().catch(async () => { await new Promise((r) => setTimeout(r, 6000)); return get() })
  }
  try {
    const native = await ask('transactions')
    return readRows(network, owner, native, await ask('transactions/trc20'), custom)
  } catch { return { items: [], hidden: 0, problem: 'offline' } }
}
