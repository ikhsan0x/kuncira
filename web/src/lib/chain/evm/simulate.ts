// Tries a call of a contract out on the servers, before anybody signs it. What comes out is measured: the balances and permissions
// are read before and after the call, in the same trial. Nothing that the app or the contract says about itself is used.
import { type Address, type Client, decodeEventLog, encodeFunctionData, getAddress, type Hex, numberToHex, pad, parseAbi, type PublicClient, toEventSelector, toHex } from 'viem'
import { MULTICALL } from '../networks'
import { type Call, type Permission, TransferError } from '../types'

/** The same contract on every network. An app that has permission from it can take tokens, as if the token had given it. */
export const PERMIT2: Address = '0x000000000022D473030F116dDEE9F6B43aC78BA3'
export const UNLIMITED = 2n ** 256n - 1n
/** Reading needs a sender, but it does not matter who. */
const NOBODY = '0x0000000000000000000000000000000000000001'
const MOST_WATCHED = 60
/** Fixed, so that a call which burns gas can never starve what is read after it. */
const READ_GAS = numberToHex(1_000_000)
/**
 * Code that passes a question on to the address in its first 20 bytes, with STATICCALL, so that the answer can leave no trace.
 * Otherwise a contract could take a note when somebody looks at a balance before the call, and pay only then.
 */
const READER = '0x601436038060146000376000600082600060003560601c5afa3d600060003e6026573d6000fd5b3d6000f3'

const abi = parseAbi([
  'function getEthBalance(address) view returns (uint256)', 'function balanceOf(address) view returns (uint256)', 'function ownerOf(uint256) view returns (address)', 'function allowance(address, address) view returns (uint256)',
  'function getApproved(uint256) view returns (address)', 'function isApprovedForAll(address, address) view returns (bool)',
])
const multiAbi = parseAbi(['function balanceOf(address, uint256) view returns (uint256)'])
export const permit2Abi = parseAbi(['function allowance(address, address, address) view returns (uint160, uint48, uint48)', 'function approve(address, address, uint160, uint48)'])
const events = [
  parseAbi(['event Transfer(address indexed from, address indexed to, uint256 value)', 'event Approval(address indexed owner, address indexed spender, uint256 value)', 'event ApprovalForAll(address indexed owner, address indexed operator, bool approved)',
    'event TransferSingle(address indexed operator, address indexed from, address indexed to, uint256 id, uint256 value)', 'event TransferBatch(address indexed operator, address indexed from, address indexed to, uint256[] ids, uint256[] values)']),
  // NFTs use the same names, but the number of the NFT is a topic.
  parseAbi(['event Transfer(address indexed from, address indexed to, uint256 indexed id)', 'event Approval(address indexed owner, address indexed spender, uint256 indexed id)']),
]
const permit2Events = parseAbi(['event Approval(address indexed owner, address indexed token, address indexed spender, uint160 amount, uint48 expiration)', 'event Permit(address indexed owner, address indexed token, address indexed spender, uint160 amount, uint48 expiration, uint48 nonce)'])

/** The names that a log of a transfer or permission can have. */
const STANDARD = new Set([...events.flat(), ...permit2Events].map((e) => toEventSelector(e)))

type Log = { address: Address; topics: [Hex, ...Hex[]]; data: Hex }
type Result = { status: Hex; returnData: Hex; gasUsed: Hex; logs?: Log[] }
type Thing = { kind: 'token' | 'nft' | 'multi'; asset: Address; id?: bigint }
export type Watched = { things: Thing[]; permissions: Omit<Permission, 'amount' | 'until'>[] }
/** What one trial measured. A thing of zero did not change. */
export type Trial = { coin: bigint; things: bigint[]; permissions: ({ before: bigint } & Allowed)[] }

const keyOf = (t: { kind: string; asset: string; id?: bigint; spender?: string }) => [t.kind, t.asset, t.id ?? '', t.spender ?? ''].join(' ').toLowerCase()
const unique = <T extends Parameters<typeof keyOf>[0]>(list: T[]) => [...new Map(list.map((t) => [keyOf(t), t])).values()]
const join = (all: Watched[]): Watched => ({ things: unique(all.flatMap((w) => w.things)), permissions: unique(all.flatMap((w) => w.permissions)) })

/** Everything of the owner that these logs mention. They only say where to look, not what happened. */
export function mentioned(owner: Address, logs: Log[]): Watched {
  const found: Watched = { things: [], permissions: [] }
  const mine = (a: string) => a.toLowerCase() === owner.toLowerCase()
  for (const log of logs) {
    const asset = getAddress(log.address)
    if (asset === PERMIT2) {
      const e = decode(permit2Events, log)
      if (e && mine(e.args.owner)) { found.permissions.push({ kind: 'permit2', asset: getAddress(e.args.token), spender: getAddress(e.args.spender) }); continue }
    }
    const e = events.map((abi) => decode(abi, log)).find((e) => e)
    if (!e) {
      // Some old collections write their own form of these. What cannot be read is not shown, so it is not signed either.
      if (STANDARD.has(log.topics[0]) && [...log.topics, log.data].join('').toLowerCase().includes(owner.slice(2).toLowerCase())) throw new TransferError('unclear')
      continue
    }
    if (e.eventName === 'Transfer' && (mine(e.args.from) || mine(e.args.to))) found.things.push('id' in e.args ? { kind: 'nft', asset, id: e.args.id } : { kind: 'token', asset })
    else if (e.eventName === 'TransferSingle' && (mine(e.args.from) || mine(e.args.to))) found.things.push({ kind: 'multi', asset, id: e.args.id })
    else if (e.eventName === 'TransferBatch' && (mine(e.args.from) || mine(e.args.to))) found.things.push(...e.args.ids.map((id): Thing => ({ kind: 'multi', asset, id })))
    else if (e.eventName === 'ApprovalForAll' && mine(e.args.owner)) found.permissions.push({ kind: 'all', asset, spender: getAddress(e.args.operator) })
    else if (e.eventName === 'Approval' && mine(e.args.owner)) found.permissions.push({ kind: 'id' in e.args ? 'nft' : 'token', asset, spender: getAddress(e.args.spender), ...('id' in e.args && { id: e.args.id }) })
  }
  return join([found])
}
function decode<const A extends typeof events[0] | typeof events[1] | typeof permit2Events>(abi: A, { topics, data }: Log) {
  try { return decodeEventLog({ abi, topics, data, strict: true }) } catch { return null }
}

const readOf = ({ kind, asset: a, spender: s, id = 0n }: Watched['permissions'][number], owner: Address) => {
  const [asset, spender] = [a as Address, s as Address]
  if (kind === 'permit2') return { address: PERMIT2, abi: permit2Abi, functionName: 'allowance', args: [owner, asset, spender] } as const
  if (kind === 'nft') return { address: asset, abi, functionName: 'getApproved', args: [id] } as const
  if (kind === 'all') return { address: asset, abi, functionName: 'isApprovedForAll', args: [owner, spender] } as const
  return { address: asset, abi, functionName: 'allowance', args: [owner, spender] } as const
}
type Allowed = { amount: bigint; until?: number }
/** What the first words of the answer to `readOf` allow now. */
function allowed({ kind, spender }: Watched['permissions'][number], [word = 0n, until = 0n]: bigint[], now = Date.now()): Allowed {
  if (kind === 'permit2') return until * 1000n > now ? { amount: word, until: Number(until) } : { amount: 0n }
  return { amount: kind === 'nft' ? BigInt(word !== 0n && word === BigInt(spender)) : word }
}

/** What a contract sees as the random number of a block. Trials would say zero, and a contract could tell them from the real thing by that. */
type Chance = { prevRandao?: Hex; difficulty?: Hex }
export async function chanceOf(client: Client): Promise<Chance> {
  const block = (await client.request({ method: 'eth_getBlockByNumber', params: ['latest', false] } as never)) as { difficulty?: Hex; mixHash?: Hex } | null
  const { difficulty, mixHash } = block ?? {}
  // Networks without proof of stake show the difficulty in its place. Servers do not agree on which of the two a trial takes it from.
  if (difficulty && BigInt(difficulty)) return { difficulty, prevRandao: pad(difficulty, { size: 32 }) }
  return mixHash ? { prevRandao: mixHash } : {}
}

type Sent = { from: Address; to: Address; data: Hex; value?: Hex; gas?: Hex; maxFeePerGas?: Hex; maxPriorityFeePerGas?: Hex }
/** `reader` is where the code for reading stands during this trial, and only then. */
export async function simulate(client: Client, calls: Sent[], chance: Chance, baseFee = 0n, reader?: Address): Promise<Result[]> {
  const block = { ...chance, ...(baseFee && { baseFeePerGas: numberToHex(baseFee) }) }
  const params = [{ blockStateCalls: [{ blockOverrides: block, ...(reader && { stateOverrides: { [reader]: { code: READER } } }), calls }] }, 'latest']
  const blocks = (await client.request({ method: 'eth_simulateV1', params } as never)) as { calls?: Result[] }[]
  const results = blocks?.[0]?.calls
  if (results?.length !== calls.length) throw new Error('The server did not try everything')
  return results
}
const worked = (r: Result) => r.status === '0x1'
/** The numbers in the answer of a read. Null when the contract has none, like for an NFT that does not exist. */
const wordsOf = (r: Result) => (worked(r) && r.returnData.length >= 66 ? r.returnData.slice(2).match(/.{64}/g)!.map((w) => BigInt(`0x${w}`)) : null)

export type Price = { gas: bigint; maxFeePerGas: bigint; maxPriorityFeePerGas: bigint }
type Tried = Call & { from: Address }
const sent = ({ from, to, value, data }: Tried, gas: bigint): Sent => ({ from, to: to as Address, value: numberToHex(value), data, gas: numberToHex(gas) })

/** One trial with everything measured. With `price` it also pays the fee. A contract could notice a free trial, and behave only there. */
async function measure(client: PublicClient, call: Tried, watched: Watched, price: Price, chance: Chance, free: boolean): Promise<Trial & { least: bigint; most: bigint; seen: Watched }> {
  const { from } = call
  // Nobody can know this address beforehand, or a contract could look whether there is something.
  const reader = toHex(crypto.getRandomValues(new Uint8Array(20)))
  const read = (to: Address, data: Hex): Sent => ({ from: NOBODY, to: reader, data: `${to}${data.slice(2)}`, gas: READ_GAS })
  const reads = [
    read(MULTICALL, encodeFunctionData({ abi, functionName: 'getEthBalance', args: [from] })),
    ...watched.things.map(({ kind, asset, id = 0n }) => read(asset, kind === 'nft' ? encodeFunctionData({ abi, functionName: 'ownerOf', args: [id] }) : kind === 'multi' ? encodeFunctionData({ abi: multiAbi, functionName: 'balanceOf', args: [from, id] }) : encodeFunctionData({ abi, functionName: 'balanceOf', args: [from] }))),
    ...watched.permissions.map((p) => { const r = readOf(p, from); return read(r.address, encodeFunctionData(r as never)) }),
  ]
  const { maxFeePerGas, maxPriorityFeePerGas } = price
  const base = free ? 0n : ((maxFeePerGas - maxPriorityFeePerGas) * 10n) / 12n
  const main = { ...sent(call, price.gas), ...(!free && { maxFeePerGas: numberToHex(maxFeePerGas), maxPriorityFeePerGas: numberToHex(maxPriorityFeePerGas) }) }
  const all = await simulate(client, [...reads, main, ...reads], chance, base, reader)
  const middle = all[reads.length]!
  if (!worked(middle)) throw new TransferError('rejected')
  const [[coins, ...things], [coinsAfter, ...thingsAfter]] = [all.slice(0, reads.length).map(wordsOf), all.slice(reads.length + 1).map(wordsOf)] as [(bigint[] | null)[], (bigint[] | null)[]]
  // A contract could break its answers only when a trial is real, so this must never pass as a problem of the server.
  const both = (a?: bigint[] | null, b?: bigint[] | null) => { if (!a !== !b) throw new TransferError('unclear'); return (b?.[0] ?? 0n) - (a?.[0] ?? 0n) }
  if (!coins || !coinsAfter) throw new Error('The balance could not be read')
  const coin = both(coins, coinsAfter)
  const n = watched.things.length
  return {
    coin: coin + (free ? 0n : BigInt(middle.gasUsed) * (base + maxPriorityFeePerGas)),
    // Servers do not agree on whether a trial pays the fee. What the call itself moved lies between these two.
    least: coin, most: coin + (free ? 0n : price.gas * maxFeePerGas),
    things: watched.things.map((t, i) => {
      if (t.kind !== 'nft') return both(things[i], thingsAfter[i])
      const has = (words?: bigint[] | null) => BigInt(words?.[0] === BigInt(from))
      return has(thingsAfter[i]) - has(things[i])
    }),
    permissions: watched.permissions.map((p, i) => {
      const [a, b] = [things[n + i], thingsAfter[n + i]]
      if (p.kind !== 'nft') both(a, b)
      return { before: allowed(p, a ?? []).amount, ...allowed(p, b ?? []) }
    }),
    seen: mentioned(from, middle.logs ?? []),
  }
}

/**
 * Joins trials into the one that costs the user the most. All of them have to agree on what comes, what goes and who gets
 * permission. If they do not, then a server is dishonest, or the contract behaves differently when it is watched.
 */
export function worst(trials: Trial[]): Trial {
  const [first, ...others] = trials
  if (!first) throw new TransferError('untried')
  const differs = () => { throw new TransferError('differs') }
  const least = (values: bigint[]) => { if (new Set(values.map((v) => (v > 0n ? 1 : v < 0n ? -1 : 0))).size > 1) differs(); return values.reduce((a, b) => (b < a ? b : a)) }
  if (others.some((t) => t.things.length !== first.things.length || t.permissions.length !== first.permissions.length)) differs()
  return {
    coin: least(trials.map((t) => t.coin)),
    things: first.things.map((_, i) => least(trials.map((t) => t.things[i]!))),
    permissions: first.permissions.map((_, i) => {
      const all = trials.map((t) => t.permissions[i]!)
      if (new Set(all.map((p) => p.amount > 0n)).size > 1) differs()
      return all.reduce((a, b) => ({ before: a.before < b.before ? a.before : b.before, amount: a.amount > b.amount ? a.amount : b.amount, ...((a.until ?? b.until) !== undefined && { until: Math.max(a.until ?? 0, b.until ?? 0) }) }))
    }),
  }
}

const reasonOf = (e: unknown) => String((e as { details?: string }).details ?? (e as Error).message)
export const cannot = (e: unknown) => (e as { code?: number }).code === -32601 || /does not exist|not (available|found|supported)|unsupported/i.test(reasonOf(e))
/**
 * Monad cannot charge a fee in a trial, and says so before the contract runs. Every other failure counts, because a contract
 * could cause it on purpose, for example with an answer that is too long for the server.
 */
const noFee = (e: unknown) => /insufficient (balance|funds)/i.test(reasonOf(e))
/** Tries the call on every server, twice on each: once for free, and once with the real fee. What is in `look` is measured in any case. */
export async function tryOut(each: PublicClient[], call: Tried, price: Price, look: Watched): Promise<{ watched: Watched; result: Trial }> {
  const looks = await Promise.allSettled(each.map(async (client) => {
    const chance = await chanceOf(client)
    return { client, chance, result: (await simulate(client, [sent(call, price.gas)], chance))[0]! }
  }))
  const able = looks.flatMap((l) => (l.status === 'fulfilled' ? [l.value] : []))
  if (!able.length) {
    const reasons = looks.flatMap((l) => (l.status === 'rejected' ? [l.reason as Error] : []))
    throw reasons.every(cannot) ? new TransferError('untried') : reasons.find((e) => !cannot(e))!
  }
  if (able.some((l) => !worked(l.result))) throw new TransferError('rejected')
  const seen = able.map((l) => mentioned(call.from, l.result.logs ?? []))
  const watched = join([look, ...seen])
  if (watched.things.length + watched.permissions.length > MOST_WATCHED + look.things.length) throw new TransferError('unclear')
  // The look had nothing before it. Where the logs name something else than there, the contract has noticed the reads or the fee.
  const named = (w: Watched) => [...w.things, ...w.permissions].map(keyOf).sort().join()
  const trials = (await Promise.all(able.map(async ({ client, chance }, i) => {
    const [free, paid] = await Promise.all([
      measure(client, call, watched, price, chance, true),
      measure(client, call, watched, price, chance, false).catch((e: Error) => { if (noFee(e)) return null; throw e instanceof TransferError ? new TransferError('differs', e) : e }),
    ])
    if ([free, paid].some((t) => t && named(t.seen) !== named(seen[i]!))) throw new TransferError('differs')
    return paid ? [free, { ...paid, coin: free.coin >= paid.least && free.coin <= paid.most ? free.coin : paid.coin }] : [free]
  }))).flat()
  return { watched, result: worst(trials) }
}

/** What each permission allows now, for the list of them. One that its contract no longer knows allows nothing. */
export async function readPermissions(client: PublicClient, owner: Address, list: Permission[]): Promise<bigint[]> {
  if (!list.length) return []
  const answers = (await client.multicall({ contracts: list.map((p) => readOf(p, owner)) as never })) as { status: string; result: unknown }[]
  return list.map((p, i) => {
    const { status, result } = answers[i]!
    return status === 'success' ? allowed(p, (Array.isArray(result) ? result : [result]).map((v: string | number | bigint | boolean) => BigInt(v))).amount : 0n
  })
}
