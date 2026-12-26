// A Sui network for tests. It speaks GraphQL, reads every transaction with Mysten's own library, and carries it out like the real network.
import { createHash } from 'node:crypto'
import { bcs } from '@mysten/sui/bcs'
import { toBase58 } from '@mysten/sui/utils'
import { verifyTransactionSignature } from '@mysten/sui/verify'
import { TransactionDataBuilder } from '@mysten/sui/transactions'
import { buildSchema, graphql } from 'graphql'

const full = (n: string) => `0x${n.padStart(64, '0')}`
export const SUI = `${full('2')}::sui::SUI`
const GENESIS: Record<string, string> = { sui: '4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S', 'sui-testnet': '69WiPg3DAQiwdxfncX6wYQ2siKwAe6L9BZthQea3JNMD' }
type Coin = { id: string; type: string; balance: bigint; owner: string; version: number; digest: string }
type Change = { who: string; coin: string; amount: bigint }
type Done = { digest: string; sender: string; status: 'SUCCESS' | 'FAILURE'; reason?: string; time: number; cost: { computation: bigint; storage: bigint; rebate: bigint }; budget?: bigint; changes: Change[] }
/** What a command works with. */
type Value = { coin: Coin; loose: boolean } | { pure: Uint8Array } | { funds: { type: string; amount: bigint } }

/** The part of the real interface that the apps use. */
const SCHEMA = buildSchema(`
  scalar JSON scalar Base64 scalar SuiAddress scalar BigInt scalar UInt53 scalar DateTime
  type Query { chainIdentifier: String epoch: Epoch address(address: SuiAddress!): Address object(address: SuiAddress!): Thing coinMetadata(coinType: String!): Metadata transaction(digest: String!): Transaction
    transactions(last: Int, filter: Filter): Transactions simulateTransaction(transaction: JSON!, checksEnabled: Boolean, doGasSelection: Boolean): Result }
  type Mutation { executeTransaction(transactionDataBcs: Base64!, signatures: [Base64!]!): Result }
  input Filter { affectedAddress: SuiAddress } input ObjectFilter { type: String }
  type Epoch { epochId: UInt53! startTimestamp: DateTime referenceGasPrice: BigInt }
  type Address { address: SuiAddress! balance(coinType: String!): Balance objects(first: Int, after: String, filter: ObjectFilter): Objects transactions(last: Int): Transactions }
  type Thing { address: SuiAddress! } type Balance { totalBalance: BigInt coinBalance: BigInt addressBalance: BigInt }
  type PageInfo { hasNextPage: Boolean! endCursor: String } type Objects { pageInfo: PageInfo! nodes: [Object!]! } type Object { address: SuiAddress! version: UInt53 digest: String contents: Contents }
  type Contents { json: JSON } type Metadata { name: String symbol: String decimals: Int }
  type Transactions { nodes: [Transaction!]! } type Transaction { digest: String! sender: Address gasInput: GasInput effects: Effects } type GasInput { gasPrice: BigInt gasBudget: BigInt } type Checkpoint { sequenceNumber: UInt53! }
  type Result { effects: Effects } type Effects { status: String timestamp: DateTime checkpoint: Checkpoint executionError: Failure gasEffects: Gas balanceChanges(first: Int): Changes }
  type Failure { message: String! } type Gas { gasSummary: Summary } type Summary { computationCost: UInt53 storageCost: UInt53 storageRebate: UInt53 }
  type Changes { nodes: [Change!]! } type Change { owner: Address amount: BigInt coinType: MoveType } type MoveType { repr: String! }
`)
class Bad extends Error {}
class Stop extends Error {}

export class SuiNode {
  coins = new Map<string, Coin>()
  held = new Map<string, bigint>()
  done: Done[] = []
  tokens = new Map<string, { name: string; symbol: string; decimals: number }>()
  /** Things that are no accounts. */
  things = new Set([full('2')])
  epoch = 1350
  started = Date.now() - 3_600_000
  price = 100n
  /** Refuses to move a coin, as its issuer can. */
  denied = ''
  readonly #chain: string
  #salt = 0
  constructor(id = 'sui') { this.#chain = GENESIS[id]!; this.tokens.set(SUI, { name: 'Sui', symbol: 'SUI', decimals: 9 }) }
  #hash = (text: string) => createHash('sha256').update(`${text} ${this.#salt++}`).digest()
  #touch(c: Coin) { c.version++; c.digest = toBase58(this.#hash(c.id)) }
  #make = (type: string, balance: bigint, owner: string): Coin => ({ id: `0x${this.#hash('coin').toString('hex')}`, type, balance, owner, version: 1, digest: toBase58(this.#hash('digest')) })

  /** Someone else pays an address, with an object or into its own balance. */
  fund(owner: string, amount: bigint, coin = SUI, held = false) {
    if (held) this.held.set(`${owner} ${coin}`, (this.held.get(`${owner} ${coin}`) ?? 0n) + amount)
    else { const c = this.#make(coin, amount, owner); this.coins.set(c.id, c) }
    const payer = `0x${this.#hash('payer').toString('hex')}`
    this.done.push({ digest: toBase58(this.#hash('fund')), sender: payer, status: 'SUCCESS', time: Date.now(), cost: { computation: 100_000n, storage: 988_000n, rebate: 0n }, changes: [{ who: payer, coin, amount: -amount }, { who: owner, coin, amount }] })
  }
  inCoins = (owner: string, coin = SUI) => [...this.coins.values()].filter((c) => c.owner === owner && c.type === coin).reduce((n, c) => n + c.balance, 0n)
  balance = (owner: string, coin = SUI) => this.inCoins(owner, coin) + (this.held.get(`${owner} ${coin}`) ?? 0n)

  /** Carries a transaction out. Problems before it starts are thrown as `Bad`, and the others become its result. */
  #run(bytes: Uint8Array, real: boolean): Done {
    let data
    try { data = bcs.TransactionData.parse(bytes).V1! } catch (e) { throw new Bad(`Invalid BCS-encoded TransactionData: ${(e as Error).message}`) }
    const { sender, gasData, expiration, kind } = data
    const program = kind.ProgrammableTransaction!
    const [coins, held] = [new Map([...this.coins].map(([k, c]) => [k, { ...c }])), new Map(this.held)]
    const [price, budget] = [BigInt(gasData.price), BigInt(gasData.budget)]
    const take = (r: { objectId: string; version: string | number | bigint; digest: string }) => {
      const c = coins.get(r.objectId)
      if (!c || String(c.version) !== String(r.version) || c.digest !== r.digest) throw new Bad(`Transaction needs to be rebuilt because object ${r.objectId} version ${r.version} is unavailable for consumption`)
      if (c.owner !== sender) throw new Bad('Transaction was not signed by the correct sender')
      return c
    }
    const pay = (owner: string, coin: string, amount: bigint) => { const k = `${owner} ${coin}`; const next = (held.get(k) ?? 0n) + amount; if (next < 0n) throw new Bad('Insufficient balance of the address'); held.set(k, next) }
    if (gasData.owner !== sender || price < this.price || budget < 1000n * price) throw new Bad('Gas price or budget too low')
    const during = expiration.ValidDuring
    if (expiration.Epoch !== undefined ? Number(expiration.Epoch) < this.epoch : !during || Number(during.minEpoch) > this.epoch || Number(during.maxEpoch) < this.epoch || Number(during.maxEpoch) > Number(during.minEpoch) + 1 || during.chain !== this.#chain) throw new Bad('Transaction Expired')
    if (!gasData.payment.length && !during) throw new Bad('Gas from the balance of an address needs a time range')
    const payment = gasData.payment.map(take)
    const paid = payment[0]
    if (paid) { for (const c of payment.slice(1)) { if (c.type !== SUI) throw new Bad('Not a gas coin'); paid.balance += c.balance; coins.delete(c.id) } if (paid.balance < budget || paid.type !== SUI) throw new Bad('Balance of gas object is lower than the needed amount') } else pay(sender, SUI, -budget)
    const inputs = program.inputs.map((i): Value => {
      if (i.Object) return { coin: take(i.Object.ImmOrOwnedObject!), loose: false }
      if (i.Pure) return { pure: Buffer.from(i.Pure.bytes, 'base64') }
      const [type, amount] = [i.FundsWithdrawal!.typeArg.Balance!, BigInt(i.FundsWithdrawal!.reservation.MaxAmountU64!)]
      pay(sender, type, -amount)
      return { funds: { type, amount } }
    })
    const before = new Map<string, bigint>()
    for (const [m, sign] of [[this.coins, -1n]] as const) for (const c of m.values()) before.set(`${c.owner} ${c.type}`, (before.get(`${c.owner} ${c.type}`) ?? 0n) + sign * c.balance)
    for (const [k, v] of this.held) before.set(k, (before.get(k) ?? 0n) - v)

    let reason: string | undefined
    const results: Value[][] = []
    try {
      type Arg = (typeof program.commands)[number]['TransferObjects'] extends infer T ? T extends { address: infer A } ? A : never : never
      const value = (a: Arg): Value => { const v = a.GasCoin ? paid && { coin: paid, loose: false } : a.Input !== undefined ? inputs[a.Input] : a.NestedResult ? results[a.NestedResult[0]]?.[a.NestedResult[1]] : results[a.Result!]?.[0]; if (!v) throw new Stop('InvalidArgument'); return v }
      const coinOf = (a: Arg) => { const v = value(a); if (!('coin' in v)) throw new Stop('CommandArgumentError: TypeMismatch'); return v }
      const number = (a: Arg) => { const v = value(a); if (!('pure' in v)) throw new Stop('CommandArgumentError'); return BigInt(bcs.u64().parse(v.pure)) }
      const cut = (c: Coin, amount: bigint): Value => { if (amount > c.balance) throw new Stop('InsufficientCoinBalance'); c.balance -= amount; return { coin: this.#make(c.type, amount, ''), loose: true } }
      for (const c of program.commands) {
        if (c.SplitCoins) { const from = coinOf(c.SplitCoins.coin).coin; results.push(c.SplitCoins.amounts.map((a) => cut(from, number(a)))) } else if (c.MergeCoins) {
          const into = coinOf(c.MergeCoins.destination).coin
          for (const s of c.MergeCoins.sources) { const v = coinOf(s); if (v.coin.type !== into.type) throw new Stop('CommandArgumentError: TypeMismatch'); into.balance += v.coin.balance; coins.delete(v.coin.id); v.loose = false }
          results.push([])
        } else if (c.MoveCall && c.MoveCall.package === full('2') && c.MoveCall.module === 'coin') {
          const [type, args] = [c.MoveCall.typeArguments[0]!, c.MoveCall.arguments]
          if (type === this.denied) throw new Stop('Coin type is on the deny list')
          if (c.MoveCall.function === 'split') { const v = coinOf(args[0]!); if (v.coin.type !== type) throw new Stop('CommandArgumentError: TypeMismatch'); results.push([cut(v.coin, number(args[1]!))]) } else if (c.MoveCall.function === 'redeem_funds') {
            const v = value(args[0]!)
            if (!('funds' in v) || v.funds.type !== type) throw new Stop('CommandArgumentError: TypeMismatch')
            results.push([{ coin: this.#make(type, v.funds.amount, ''), loose: true }])
          } else throw new Stop('FunctionNotFound')
        } else if (c.TransferObjects) {
          const to = value(c.TransferObjects.address)
          if (!('pure' in to)) throw new Stop('CommandArgumentError')
          for (const o of c.TransferObjects.objects) { const v = coinOf(o); v.coin.owner = `0x${Buffer.from(to.pure).toString('hex')}`; v.loose = false; coins.set(v.coin.id, v.coin) }
          results.push([])
        } else throw new Stop('Unsupported')
      }
      if (results.flat().some((v) => 'coin' in v && v.loose)) throw new Stop('UnusedValueWithoutDrop')
    } catch (e) { if (!(e instanceof Stop)) throw e; reason = e.message }
    const changed = [...coins.values()].filter((c) => { const old = this.coins.get(c.id); return !old || old.balance !== c.balance || old.owner !== c.owner || c.id === paid?.id })
    const cost = { computation: 1000n * price, storage: 988_000n * BigInt(changed.length), rebate: 978_120n * BigInt(changed.filter((c) => this.coins.has(c.id)).length + [...this.coins.keys()].filter((id) => !coins.has(id)).length) }
    if (cost.computation + cost.storage > budget) reason = 'Insufficient Gas.'
    const fee = cost.computation + cost.storage - cost.rebate
    if (paid) paid.balance -= fee
    else pay(sender, SUI, budget - fee)
    for (const c of changed) this.#touch(c)
    for (const c of coins.values()) before.set(`${c.owner} ${c.type}`, (before.get(`${c.owner} ${c.type}`) ?? 0n) + c.balance)
    for (const [k, v] of held) before.set(k, (before.get(k) ?? 0n) + v)
    const changes = [...before].filter(([, n]) => n).map(([k, amount]) => { const [who, coin] = k.split(' ') as [string, string]; return { who, coin, amount } })
    const result: Done = { digest: TransactionDataBuilder.getDigestFromBytes(bytes), sender, status: reason ? 'FAILURE' : 'SUCCESS', ...(reason ? { reason } : {}), time: Date.now(), cost, budget, changes: reason ? [] : changes }
    if (real) {
      if (reason) throw new Error(`The app sent a transfer that fails: ${reason}`)
      this.coins = coins
      this.held = held
      this.done.push(result)
    }
    return result
  }

  #effects = (d: Done) => ({
    status: d.status, timestamp: new Date(d.time).toISOString(), executionError: d.reason ? { message: d.reason } : null,
    gasEffects: { gasSummary: { computationCost: Number(d.cost.computation), storageCost: Number(d.cost.storage), storageRebate: Number(d.cost.rebate) } },
    balanceChanges: { nodes: d.changes.map((c) => ({ owner: { address: c.who }, amount: String(c.amount), coinType: { repr: c.coin } })) },
  })
  #show = (d: Done) => ({ digest: d.digest, sender: { address: d.sender }, gasInput: { gasPrice: String(this.price), gasBudget: String(d.budget ?? 0n) }, effects: { ...this.#effects(d), checkpoint: { sequenceNumber: this.done.indexOf(d) + 1 } } })
  #of = (address: string) => this.done.filter((d) => d.sender === address || d.changes.some((c) => c.who === address))
  #type = (text: string) => { const [id = '', ...rest] = text.split('::'); return [full(id.slice(2)), ...rest].join('::') }

  async answer(body: string): Promise<{ status: number; body: string }> {
    const { query, variables } = JSON.parse(body) as { query: string; variables?: Record<string, unknown> }
    const root = {
      chainIdentifier: this.#chain,
      epoch: { epochId: this.epoch, startTimestamp: new Date(this.started).toISOString(), referenceGasPrice: String(this.price) },
      object: ({ address }: { address: string }) => (this.things.has(address) || this.coins.has(address) ? { address } : null),
      coinMetadata: ({ coinType }: { coinType: string }) => this.tokens.get(this.#type(coinType)) ?? null,
      transaction: ({ digest }: { digest: string }) => { const d = this.done.find((x) => x.digest === digest); return d ? this.#show(d) : null },
      transactions: ({ last, filter }: { last: number; filter: { affectedAddress: string } }) => ({ nodes: this.#of(filter.affectedAddress).slice(-last).map(this.#show) }),
      address: ({ address }: { address: string }) => ({
        address,
        balance: ({ coinType }: { coinType: string }) => { const t = this.#type(coinType); const [c, all] = [this.inCoins(address, t), this.balance(address, t)]; return { totalBalance: String(all), coinBalance: String(c), addressBalance: String(all - c) } },
        transactions: ({ last }: { last: number }) => ({ nodes: this.#of(address).slice(-last).map(this.#show) }),
        objects: ({ first, after, filter }: { first: number; after?: string; filter: { type: string } }) => {
          const type = this.#type(/^0x2::coin::Coin<(.*)>$/.exec(filter.type)![1]!)
          const list = [...this.coins.values()].filter((c) => c.owner === address && c.type === type)
          const at = Number(after ?? 0)
          return { pageInfo: { hasNextPage: list.length > at + first, endCursor: String(at + first) }, nodes: list.slice(at, at + first).map((c) => ({ address: c.id, version: c.version, digest: c.digest, contents: { json: { id: c.id, balance: String(c.balance) } } })) }
        },
      }),
      simulateTransaction: ({ transaction }: { transaction: { bcs: { value: string } } }) => ({ effects: this.#effects(this.#run(Buffer.from(transaction.bcs.value, 'base64'), false)) }),
      executeTransaction: async ({ transactionDataBcs, signatures }: { transactionDataBcs: string; signatures: string[] }) => {
        const bytes = Buffer.from(transactionDataBcs, 'base64')
        const again = this.done.find((d) => d.digest === TransactionDataBuilder.getDigestFromBytes(bytes))
        if (again) return { effects: this.#effects(again) }
        let sender
        try { sender = bcs.TransactionData.parse(bytes).V1!.sender; if ((await verifyTransactionSignature(bytes, signatures[0]!, {} as never)).toSuiAddress() !== sender) throw new Error('another key') } catch (e) { throw new Bad(`Invalid argument: Invalid user signature: ${(e as Error).message}`) }
        return { effects: this.#effects(this.#run(bytes, true)) }
      },
    }
    const { data, errors } = await graphql({ schema: SCHEMA, source: query, rootValue: root, variableValues: variables ?? {} })
    const failed = errors?.map((e) => ({ message: e.message, extensions: { code: e.originalError instanceof Bad ? 'BAD_USER_INPUT' : 'INTERNAL_SERVER_ERROR' } }))
    return { status: 200, body: JSON.stringify({ data, ...(failed ? { errors: failed } : {}) }) }
  }
}
