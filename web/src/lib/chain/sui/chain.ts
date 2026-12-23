// Sui, through the GraphQL interface that replaced the older one in 2026.
import { base64 } from '@scure/base'
import { WrongNetwork } from '../endpoint'
import type { Network, Token } from '../networks'
import { type Json, Servers, serversFor } from '../servers'
import { describeToken } from '../token-info'
import { type Address, type Chain, type HistoryItem, type Holding, type Prepared, Refused, TransferError, type TransferRequest } from '../types'
import { SUI } from './address'
import { decodeOrder, encodeOrder, idOf, type Order, type Ref } from './transaction'

const LIFETIME = 10 * 60_000
/** Servers give coin objects in pages of fifty. A transfer never uses more objects than this. */
const [PAGE, MOST] = [50, 200]
/** Enough for any transfer while its fee is still unknown, and the most that a fee may be. */
const [TRY, MOST_FEE] = [50_000_000n, 500_000_000n]
const DAY = 86_400_000
/** Smaller payments from others are advertising. */
const SMALLEST = 10_000_000n

const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const list = (value: unknown): Json[] => { if (!Array.isArray(value)) throw new Error('Expected a list'); return value.map(object) }
const nodes = (value: unknown) => list(object(value).nodes)
/** An amount that must be there, because an empty answer would look like an empty account. */
const units = (value: unknown): bigint => { if (!/^-?\d{1,20}$/.test(String(value))) throw new Error('Expected a whole number'); return BigInt(value as string) }

export const suiServers = (network: Network, urls: string[]) => serversFor(`${network.id} ${network.genesis}`, urls, () => new Servers(urls, async (ask) => {
  if (object((await ask('', { query: '{ chainIdentifier }' })).data).chainIdentifier !== network.genesis) throw new WrongNetwork(`Not ${network.name}`)
}, (answer) => {
  const error = Array.isArray(answer.errors) ? object(answer.errors[0]) : undefined
  return error && `${object(error.extensions).code}: ${error.message}`
}))

type Balance = { coins: bigint; held: bigint }
type Coin = Ref & { balance: bigint }
const GAS = 'gasEffects { gasSummary { computationCost storageCost storageRebate } }'
/** The network returns what was once paid for storage. After joining many coins, that is more than the fee, and this is below zero. */
const netOf = (effects: Json) => { const g = object(object(effects.gasEffects).gasSummary); return units(g.computationCost) + units(g.storageCost) - units(g.storageRebate) }
const atLeastZero = (n: bigint) => (n > 0n ? n : 0n)

/** Takes the largest coins first, until they are enough. */
function pick(coins: Coin[], goal: bigint): Coin[] | null {
  let sum = 0n
  const chosen: Coin[] = []
  for (const c of coins.slice(0, MOST)) { chosen.push(c); sum += c.balance; if (sum >= goal) return chosen }
  return null
}

export function openSui(network: Network, servers: Servers, random: () => number = () => crypto.getRandomValues(new Uint32Array(1))[0]!): Chain {
  const chain = network.genesis!
  const typeOf = (asset: string) => (asset === 'native' ? SUI : asset)
  const query = async (text: string, variables: Json = {}) => object((await servers.ask('', { query: text, variables })).data)

  /** The coin objects of one kind, the largest first. */
  async function coinsOf(owner: Address, coin: string): Promise<Coin[]> {
    const found: Coin[] = []
    let after: unknown = null
    for (let pages = 0; pages < MOST / PAGE; pages++) {
      const page = object(object((await query(`query($a: SuiAddress!, $t: String!, $p: String) { address(address: $a) { objects(first: ${PAGE}, after: $p, filter: { type: $t }) { pageInfo { hasNextPage endCursor } nodes { address version digest contents { json } } } } }`, { a: owner, t: `0x2::coin::Coin<${coin}>`, p: after })).address).objects)
      for (const n of nodes(page)) found.push({ id: String(n.address), version: units(n.version), digest: String(n.digest), balance: units(object(object(n.contents).json).balance) })
      const info = object(page.pageInfo)
      if (info.hasNextPage !== true) break
      after = info.endCursor
    }
    return found.filter((c) => c.balance > 0n).sort((a, b) => (a.balance > b.balance ? -1 : a.balance < b.balance ? 1 : 0))
  }
  /** Lets the network try a transfer without carrying it out, and says what it takes at most. */
  async function attempt(order: Order): Promise<bigint> {
    const effects = object(object((await query(`query($t: JSON!) { simulateTransaction(transaction: $t, checksEnabled: true, doGasSelection: false) { effects { status executionError { message } ${GAS} } } }`, { t: { bcs: { value: base64.encode(encodeOrder(order, chain)) } } })).simulateTransaction).effects)
    if (effects.status !== 'SUCCESS') { const reason = String(object(effects.executionError).message); throw new TransferError(/insufficient gas/i.test(reason) ? 'gas' : /den(y|ied)|paus|frozen/i.test(reason) ? 'frozen' : 'rejected', effects.executionError) }
    const g = object(object(effects.gasEffects).gasSummary)
    return units(g.computationCost) + units(g.storageCost)
  }

  async function prepare({ from, to, holding, amount, pending = [] }: TransferRequest): Promise<Prepared> {
    if (amount !== 'all' && amount <= 0n) throw new TransferError('amount')
    if (amount !== 'all' && amount > holding.balance) throw new TransferError('balance')
    // The last transfer may still use the same coins. Until it is known, a second one could pay twice.
    for (const digest of pending) if (!(await query('query($d: String!) { transaction(digest: $d) { digest } }', { d: digest })).transaction) throw new TransferError('busy')

    const coin = typeOf(holding.asset)
    const token = coin !== SUI
    const state = await query('query($a: SuiAddress!, $b: SuiAddress!, $s: String!, $c: String!) { epoch { epochId startTimestamp referenceGasPrice } from: address(address: $a) { sui: balance(coinType: $s) { coinBalance addressBalance } coin: balance(coinType: $c) { coinBalance addressBalance } } to: address(address: $b) { transactions(last: 1) { nodes { digest } } balance(coinType: $s) { totalBalance } } thing: object(address: $b) { address } }', { a: from, b: to, s: SUI, c: coin })
    if (state.thing) throw new TransferError('contract')
    const balance = (value: unknown): Balance => ({ coins: units(object(value).coinBalance), held: units(object(value).addressBalance) })
    const [mine, target, epoch] = [object(state.from), object(state.to), object(state.epoch)]
    const [sui, what] = [balance(mine.sui), balance(mine.coin)]
    const [suiCoins, tokenCoins] = await Promise.all([sui.coins ? coinsOf(from, SUI) : [], token && what.coins ? coinsOf(from, coin) : []])
    const price = units(epoch.referenceGasPrice)
    const now = Number(units(epoch.epochId))
    // A transfer works until the end of the day, or of the next one when this one is almost over.
    const last = Date.now() - Date.parse(String(epoch.startTimestamp)) < DAY - 3_600_000 ? now : now + 1
    const nonce = random()

    /** Everything about a transfer except the exact fee. Null when the coins do not cover it. */
    const compose = (value: bigint, budget: bigint): Order | null => {
      const order = { sender: from, to, coin, amount: value, price, budget, first: now, last, nonce, coins: [] as Ref[], held: 0n, gas: [] as Ref[] }
      const bare = (coins: Coin[]): Ref[] => coins.map(({ id, version, digest }) => ({ id, version, digest }))
      if (!token) { const gas = pick(suiCoins, value + budget); if (gas) return { ...order, gas: bare(gas), nonce: 0, first: 0 } }
      const gas = token ? pick(suiCoins, budget) : null
      // Without enough coins for the fee, the balance that the address itself holds pays it.
      if (!gas && sui.held < budget) return null
      const [objects, held] = token ? [tokenCoins, what.held] : [suiCoins, sui.held - budget]
      const fee = gas ? { gas: bare(gas), nonce: 0, first: 0 } : {}
      if (held >= value) return { ...order, ...fee, held: value }
      const chosen = pick(objects, value)
      if (chosen) return { ...order, ...fee, coins: bare(chosen) }
      const every = objects.slice(0, MOST)
      const rest = value - every.reduce((n, c) => n + c.balance, 0n)
      return every.length && rest <= held ? { ...order, ...fee, coins: bare(every), held: rest } : null
    }
    const total = token ? holding.balance : sui.coins + sui.held
    const first = TRY < sui.coins + sui.held ? TRY : (sui.coins + sui.held) / 2n
    const wanted = amount === 'all' ? total : amount
    const trial = first > 0n ? compose(token || wanted + first <= total ? wanted : total - first, first) : null
    if (!trial) throw new TransferError('gas')
    const cost = await attempt(trial)
    // A fifth more than now, because the price can change a little, and the first digits of every fee are fixed.
    const budget = (cost * 12n) / 10n + 1000n * price
    if (budget > MOST_FEE) throw new TransferError('rejected')
    const value = amount === 'all' && !token ? total - budget : wanted
    const order = value > 0n ? compose(value, budget) : null
    if (!order) throw new TransferError('gas')
    await attempt(order)

    const unsigned = base64.encode(encodeOrder(order, chain))
    const read = decodeOrder(base64.decode(unsigned), chain)
    if (read.sender !== from || read.to !== to || read.coin !== coin || read.amount !== value || read.budget !== budget) throw new Error('The transaction does not match the request')
    const unused = !nodes(target.transactions).length && !units(object(target.balance).totalBalance)
    return { unsigned, transfer: { to, asset: holding.asset, amount: read.amount }, maxFee: budget, expires: last, stale: Date.now() + LIFETIME, notes: unused ? ['unused'] : [] }
  }

  return {
    async holdings(owner, custom) {
      const { native } = network
      const coins: (Token | null)[] = [null, ...network.tokens, ...custom]
      const found: bigint[] = []
      // Questions have a limit of five thousand letters.
      for (let at = 0; at < coins.length; at += 25) {
        const part = coins.slice(at, at + 25).map((t) => ({ address: owner, coinType: t?.address ?? SUI }))
        const answer = await query(`query($a: SuiAddress!${part.map((_, i) => `, $c${i}: String!`).join('')}) { address(address: $a) { ${part.map((_, i) => `b${i}: balance(coinType: $c${i}) { totalBalance }`).join(' ')} } }`, { a: owner, ...Object.fromEntries(part.map((p, i) => [`c${i}`, p.coinType])) })
        found.push(...part.map((_, i) => units(object(object(answer.address)[`b${i}`]).totalBalance)))
      }
      return coins.map((t, i): Holding => (t ? { network, asset: t.address, symbol: t.symbol, name: t.name, decimals: t.decimals, balance: found[i]!, price: null, custom: t.custom } : { network, asset: 'native', symbol: native.symbol, name: native.name, decimals: native.decimals, balance: found[i]!, price: null }))
    },
    async lookup(coin) {
      const found = object((await query('query($c: String!) { coinMetadata(coinType: $c) { name symbol decimals } }', { c: coin })).coinMetadata)
      return found.decimals === undefined ? null : describeToken(network, coin, String(found.symbol ?? ''), String(found.name ?? ''), Number(found.decimals))
    },
    prepare,
    async broadcast(signed) {
      const [bytes, signature] = signed.split('.') as [string, string]
      const verdicts = (await servers.askEach('', { query: 'mutation($t: Base64!, $s: [Base64!]!) { executeTransaction(transactionDataBcs: $t, signatures: $s) { effects { status } } }', variables: { t: bytes, s: [signature] } })).map((a) => {
        if (a instanceof Error) return a.message.startsWith('BAD_USER_INPUT') ? new Refused(a.message.slice(16)) : a
        return object(object(object(a.data).executeTransaction).effects).status ? null : new Error('The answer makes no sense')
      })
      if (verdicts.some((v) => v === null)) return
      // Its coins look used when this very transfer has already used them.
      if ((await servers.askEach('', { query: 'query($d: String!) { transaction(digest: $d) { digest } }', variables: { d: idOf(base64.decode(bytes)) } })).some((a) => !(a instanceof Error) && object(a.data).transaction)) return
      throw verdicts.find((v) => !(v instanceof Refused)) ?? verdicts[0]!
    },
    async outcome({ hash, expires }) {
      const answers = (await servers.askEach('', { query: `query($d: String!) { epoch { epochId } transaction(digest: $d) { effects { status ${GAS} } } }`, variables: { d: hash } })).map((a) => (a instanceof Error ? a : object(a.data)))
      const done = answers.find((a) => !(a instanceof Error) && a.transaction)
      if (done && !(done instanceof Error)) { const effects = object(object(done.transaction).effects); return { status: effects.status === 'SUCCESS' ? 'success' : 'failed', fee: atLeastZero(netOf(effects)) } }
      // Both parts of an answer belong to the same moment, so the days that could have taken it are complete.
      const gone = expires !== undefined && answers.every((a) => !(a instanceof Error) && a.transaction === null && Number(units(object(a.epoch).epochId)) > expires)
      return gone ? { status: 'failed', fee: 0n } : { status: 'pending' }
    },
    async history(owner, custom) {
      let found: Json[]
      try { found = nodes((await query(`query($a: SuiAddress!) { transactions(last: 50, filter: { affectedAddress: $a }) { nodes { digest sender { address } effects { status timestamp ${GAS} balanceChanges(first: 50) { nodes { owner { address } amount coinType { repr } } } } } } }`, { a: owner })).transactions) } catch { return { items: [], hidden: 0, problem: 'offline' } }
      const items: HistoryItem[] = []
      let hidden = 0
      const known = new Map([{ address: SUI, asset: 'native', ...network.native }, ...[...network.tokens, ...custom].map((t) => ({ ...t, asset: t.address }))].map((c) => [c.address, c]))
      for (const t of found.reverse()) {
        const effects = object(t.effects)
        const sender = object(t.sender).address
        if (effects.status !== 'SUCCESS') continue
        const changes = nodes(effects.balanceChanges).map((c) => ({ who: String(object(c.owner).address), amount: units(c.amount), coin: String(object(c.coinType).repr) }))
        const fee = sender === owner ? netOf(effects) : undefined
        for (const coin of new Set(changes.map((c) => c.coin))) {
          const all = changes.filter((c) => c.coin === coin)
          // The fee is a part of what left the account.
          const change = all.filter((c) => c.who === owner).reduce((n, c) => n + c.amount, coin === SUI ? fee ?? 0n : 0n)
          const about = known.get(coin)
          if (!change) continue
          if (!about || (change > 0n && sender !== owner && change < (coin === SUI ? SMALLEST : 10n ** BigInt(Math.max(0, about.decimals - 2))))) { if (change > 0n && sender !== owner) hidden++; continue }
          const others = all.filter((c) => c.who !== owner && c.amount > 0n === change < 0n).sort((a, b) => (a.amount > b.amount === change < 0n ? -1 : 1))
          items.push({
            hash: String(t.digest), networkId: network.id, direction: change > 0n ? 'in' : 'out', other: others[0]?.who ?? String(sender ?? owner), asset: about.asset, symbol: about.symbol, decimals: about.decimals, amount: (change < 0n ? -change : change).toString(),
            time: Date.parse(String(effects.timestamp)), status: 'success', ...(fee === undefined ? {} : { fee: atLeastZero(fee).toString() }),
          })
        }
      }
      return { items, hidden }
    },
  }
}
