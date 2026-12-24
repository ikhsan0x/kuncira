// Builds a call of a contract that an app asks for, tries it out, and reads it back from its bytes.
import { type Address, encodeFunctionData, erc20Abi, erc721Abi, type Hex, type PublicClient, serializeTransaction, zeroAddress } from 'viem'
import { type Network, networkByChain } from '../networks'
import { imitates, tidy } from '../token-info'
import { type AssetInfo, type CallRequest, type Change, type Permission, type PermitKind, type PreparedCall, TransferError } from '../types'
import { lookupToken } from './balances'
import { isCall, readApproval, readCall } from './read'
import { PERMIT2, permit2Abi, tryOut, type Watched } from './simulate'
import { l1Fee, quote } from './transfer'

/** Far above a usual swap, also on rollups, and small enough that the trial has room for its reads. */
const MOST_GAS = 10_000_000n
/** Prices and balances move on, so a trial is trusted only for a minute. */
const FRESH = 60_000

/** An account that only points to a contract (EIP-7702) belongs to a person, who can point it anywhere. */
const isCode = (code: Hex | undefined) => !!code && code !== '0x' && !code.toLowerCase().startsWith('0xef0100')
export async function isContract(each: PublicClient[], address: Address): Promise<boolean> {
  const answers = (await Promise.all(each.map((c) => c.getCode({ address }).then(isCode, () => null)))).filter((a) => a !== null)
  if (!answers.length) throw new Error('The contract could not be read')
  return answers.every(Boolean)
}

export async function prepareCall({ client, each, network, from: owner, to: target, value, data, native, custom }: CallRequest & { client: PublicClient; each: PublicClient[]; network: Network }): Promise<PreparedCall> {
  const [from, to] = [owner as Address, target as Address]
  if (!isCall(data)) throw new Error('Not a call of a contract')
  if (value > native.balance) throw new TransferError('balance')
  if (native.balance === 0n) throw new TransferError('gas')
  if (!(await isContract(each, to))) throw new TransferError('no-contract')
  const { nonce, gas, maxFeePerGas, maxPriorityFeePerGas } = await quote(client, from, { to, value, data }, MOST_GAS)
  const unsigned = serializeTransaction({ type: 'eip1559', chainId: network.chainId, nonce, to, value, data, gas, maxFeePerGas, maxPriorityFeePerGas })
  const maxFee = gas * maxFeePerGas + (await l1Fee(client, network, unsigned))
  if (value + maxFee > native.balance) throw new TransferError('gas')

  const call = readCall(unsigned)
  if (call.to.toLowerCase() !== to.toLowerCase() || call.value !== value || call.data !== data || networkByChain(call.chainId)?.id !== network.id) throw new Error('The transaction does not match the request')
  const approval = readApproval(data)
  const look: Watched = {
    // The contract itself can be a token as well. Wrapping a coin, for example, gives tokens without the usual log.
    things: [...new Set([...network.tokens, ...custom].map((t) => t.address as Address).concat(call.to as Address))].map((asset) => ({ kind: 'token', asset })),
    permissions: approval ? [{ kind: 'token', asset: call.to, spender: approval.spender }] : [],
  }
  const { watched, result } = await tryOut(each, { ...call, from }, { gas, maxFeePerGas, maxPriorityFeePerGas }, look)

  const measured = watched.things.map((t, i) => ({ ...t, amount: result.things[i]! })).filter((t) => t.amount !== 0n)
  // A collection answers like a token, with how many of its NFTs there are. That says nothing new when the NFTs are shown.
  const nfts = (asset: Address) => measured.filter((t) => t.kind === 'nft' && t.asset === asset).reduce((sum, t) => sum + t.amount, 0n)
  const moved = measured.filter((t) => t.kind !== 'token' || t.amount !== nfts(t.asset))
  // What became more, and what was asked for. Taking tokens uses permission up, and some tokens report the rest of it. Permit2 does
  // not, and there even a smaller amount can be allowed for longer.
  const direct = (p: Permission) => p.kind === 'permit2' || (!!approval && p.kind === 'token' && p.asset === call.to && p.spender === approval.spender)
  const granted = watched.permissions.map((p, i): Permission & { before: bigint } => ({ ...p, ...result.permissions[i]! })).filter((p) => p.amount > 0n && (p.amount >= p.before || direct(p)))
  const strangers = await Promise.all([...new Set(granted.map((p) => p.spender))].map((s) => isContract(each, s as Address)))
  if (strangers.includes(false)) throw new TransferError('stranger')
  // Without this, a permission that nothing shows would look like the end of one.
  if (approval?.amount && approval.spender !== zeroAddress && !granted.length) throw new TransferError('unclear')
  const balances = await Promise.all(granted.map((p) => (p.kind === 'token' || p.kind === 'permit2' ? client.readContract({ address: p.asset as Address, abi: erc20Abi, functionName: 'balanceOf', args: [from] }) : 0n)))
  const known = describe(client, network)
  // Coins that go along have left for sure. What came back in the trial is another line, because it may stay away the next time.
  const coins = call.value && result.coin > -call.value ? [-call.value, result.coin + call.value] : [result.coin]
  const coin = coins.filter(Boolean).map((amount): Change => ({ asset: 'native', amount, info: { symbol: network.native.symbol, name: network.native.name, decimals: network.native.decimals, problem: 'known' } }))
  return {
    unsigned, call: { to: call.to, value: call.value, data: call.data }, maxFee, stale: Date.now() + FRESH,
    effects: {
      quiet: !coin.length && !moved.length && result.permissions.every((p) => p.amount === p.before),
      changes: [...coin, ...(await Promise.all(moved.map(async ({ kind, asset, id, amount }): Promise<Change> => ({ asset, amount, info: await known(asset, kind !== 'token'), ...(id !== undefined && { id }) }))))],
      permissions: await Promise.all(granted.map(async ({ before: _, ...p }, i) => ({ ...p, balance: balances[i]!, info: await known(p.asset as Address, p.kind === 'nft' || p.kind === 'all') }))),
    },
  }
}

/** What a token or a collection of NFTs is called. Names are untrusted text, except those of built-in tokens. */
export function describe(client: PublicClient, network: Network) {
  const asked = new Map<string, Promise<AssetInfo>>()
  const read = async (asset: Address, collection: boolean): Promise<AssetInfo> => {
    const own = network.tokens.find((t) => t.address === asset)
    if (own) return { symbol: own.symbol, name: own.name, decimals: own.decimals, problem: 'known' }
    const found = collection ? null : await lookupToken(client, network, asset)
    if (found) return { symbol: found.token.symbol, name: found.token.name, decimals: found.token.decimals, problem: found.problem }
    const [symbol, name] = (await client.multicall({ contracts: (['symbol', 'name'] as const).map((functionName) => ({ address: asset, abi: erc20Abi, functionName })) })).map((r) => (r.status === 'success' ? String(r.result) : ''))
    const info = { symbol: tidy(symbol!, 12), name: tidy(name!, 40), decimals: null }
    return { ...info, problem: !info.symbol && !info.name ? 'nameless' : [info.symbol, info.name].some((text) => imitates(network, text)) ? 'impostor' : 'none' }
  }
  return (asset: Address, collection: boolean) => { const key = `${asset} ${collection}`; let info = asked.get(key); if (!info) asked.set(key, (info = read(asset, collection))); return info }
}

/** What ends a permission, as a request. */
export function takingBack(kind: PermitKind, asset: Address, spender: Address, id: bigint) {
  if (kind === 'token') return { kind: 'approve', token: asset, spender, amount: 0n } as const
  if (kind === 'permit2') return { kind: 'call', call: { to: PERMIT2, value: 0n, data: encodeFunctionData({ abi: permit2Abi, functionName: 'approve', args: [asset, spender, 0n, 0] }) } } as const
  const data = kind === 'all' ? encodeFunctionData({ abi: erc721Abi, functionName: 'setApprovalForAll', args: [spender, false] }) : encodeFunctionData({ abi: erc721Abi, functionName: 'approve', args: [zeroAddress, id] })
  return { kind: 'call', call: { to: asset, value: 0n, data } } as const
}
