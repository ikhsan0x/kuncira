// A Solana node for tests. The transactions run in LiteSVM, which contains the real programs, fees and rent rules.
import { address, getBase58Decoder, getBase58Encoder, getBase64Decoder, getBase64Encoder, getCompiledTransactionMessageDecoder, getTransactionDecoder, lamports } from '@solana/kit'
import { FailedTransactionMetadata, LiteSVM } from 'litesvm'

const GENESIS: Record<string, string> = { solana: '5eykt4UsFv8P8NJdTREpY1vzqKqZKvdpKuc147dw2N9d', 'solana-devnet': 'EtWTRABZaYq6iMfeYKouRu166VU2xqa1wcaWoxPkrZBG' }
export const USDC = 'EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v'
export const USDT = 'Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB'
const [SYSTEM, TOKEN, ASSOCIATED] = ['11111111111111111111111111111111', 'TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA', 'ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL']
const FEE = 5000n
const [encode58, decode58] = [(b: Uint8Array) => getBase58Decoder().decode(b), (s: string) => new Uint8Array(getBase58Encoder().encode(s))]
const [encode64, decode64] = [(b: Uint8Array) => getBase64Decoder().decode(b), (s: string) => new Uint8Array(getBase64Encoder().encode(s))]
const u64 = (n: bigint) => { const b = new Uint8Array(8); new DataView(b.buffer).setBigUint64(0, n, true); return b }
const read64 = (b: Uint8Array, at: number) => new DataView(b.buffer, b.byteOffset).getBigUint64(at, true)

type Step = { program: string; accounts: string[]; data: Uint8Array }
type Kept = { slot: number; time: number; err: unknown; fee: bigint; keys: string[]; steps: Step[]; before: bigint[]; after: bigint[]; boxesBefore: object[]; boxesAfter: object[] }

export class SolanaNode {
  svm = new LiteSVM()
  kept = new Map<string, Kept>()
  /** Accepts transactions without telling anyone what became of them, as during congestion. */
  silent = false
  /** Loses transactions on the way. */
  loses = false
  /** Added to the price that other people pay for their work. */
  price = 0
  #height = 462_000_000

  constructor() { for (const mint of [USDC, USDT]) this.placeMint(mint, 6) }

  placeMint(mint: string, decimals: number, program = TOKEN, extra: Uint8Array = new Uint8Array(0)) {
    const data = new Uint8Array(82 + extra.length)
    data.set(u64(10n ** 15n), 36)
    data.set([decimals, 1], 44)
    data.set(extra, 82)
    this.#set(mint, data, program)
  }
  #set(at: string, data: Uint8Array, program: string) {
    this.svm.setAccount({ address: address(at), data, executable: false, lamports: lamports(this.svm.minimumBalanceForRentExemption(BigInt(data.length))), programAddress: address(program), space: BigInt(data.length) })
  }
  fund(owner: string, amount: bigint) { this.svm.airdrop(address(owner), lamports(amount)) }
  /** `at` is the token account, which the caller computes. */
  setToken(at: string, mint: string, owner: string, amount: bigint, program = TOKEN) {
    const data = new Uint8Array(165)
    data.set(decode58(mint), 0); data.set(decode58(owner), 32); data.set(u64(amount), 64); data[108] = 1
    this.#set(at, data, program)
  }
  freeze(at: string) {
    const a = this.svm.getAccount(address(at))
    if (!a.exists) throw new Error('No such account')
    const data = new Uint8Array(a.data)
    data[108] = 2
    this.svm.setAccount({ ...a, data })
  }
  balance = (owner: string) => this.svm.getBalance(address(owner)) ?? 0n
  tokens = (at: string) => { const a = this.svm.getAccount(address(at)); return a.exists && a.data.length >= 165 ? read64(new Uint8Array(a.data), 64) : null }
  /** Makes every known block too old. */
  forget() { this.svm.expireBlockhash(); this.#height += 1000 }

  answer(network: string, post: string): unknown {
    const { id, method, params = [] } = JSON.parse(post) as { id: number; method: string; params?: unknown[] }
    try { return { jsonrpc: '2.0', id, result: this.#ask(network, method, params) } } catch (e) {
      const { code = -32602, message, data } = e as { code?: number; message: string; data?: unknown }
      return { jsonrpc: '2.0', id, error: { code, message, data } }
    }
  }

  #ask(network: string, method: string, [first, second]: unknown[]): unknown {
    const value = (value: unknown) => ({ context: { slot: this.#height }, value })
    const options = (second ?? {}) as { encoding?: string; accounts?: { addresses: string[] }; limit?: number }
    switch (method) {
      case 'getGenesisHash': return GENESIS[network]
      case 'getBlockHeight': return ++this.#height
      case 'getLatestBlockhash': return value({ blockhash: this.svm.latestBlockhash(), lastValidBlockHeight: ++this.#height + 150 })
      case 'getMinimumBalanceForRentExemption': return Number(this.svm.minimumBalanceForRentExemption(BigInt(first as number)))
      case 'getRecentPrioritizationFees': return Array.from({ length: 150 }, (_, i) => ({ slot: this.#height - i, prioritizationFee: this.price }))
      case 'getMultipleAccounts': return value((first as string[]).map((a) => this.#account(a, options.encoding === 'jsonParsed')))
      case 'getFeeForMessage': return value(Number(this.#fee(decode64(first as string))))
      case 'simulateTransaction': {
        // The trial uses the newest block and needs no signature.
        const raw = decode64(first as string)
        const trial = this.svm.withSigverify(false).withBlockhashCheck(false)
        const run = trial.simulateTransaction(getTransactionDecoder().decode(raw))
        this.svm.withSigverify(true).withBlockhashCheck(true)
        if (run instanceof FailedTransactionMetadata) return value({ err: problem(run), unitsConsumed: Number(run.meta().computeUnitsConsumed()), accounts: null })
        const after = new Map(run.postAccounts().map((a) => [String(a.address), a]))
        return value({ err: null, unitsConsumed: Number(run.meta().computeUnitsConsumed()), accounts: options.accounts?.addresses.map((a) => { const x = after.get(a); return x ? { lamports: Number(x.lamports), owner: x.programAddress, data: [encode64(new Uint8Array(x.data)), 'base64'] } : null }) ?? null })
      }
      case 'sendTransaction': return this.#send(decode64(first as string))
      case 'getSignatureStatuses': return value((first as string[]).map((s) => { const k = this.silent ? undefined : this.kept.get(s); return k ? { slot: k.slot, confirmations: null, err: k.err, confirmationStatus: 'confirmed' } : null }))
      case 'getSignaturesForAddress': return [...this.kept].reverse().filter(([, k]) => k.keys.includes(first as string)).slice(0, options.limit).map(([signature, k]) => ({ signature, slot: k.slot, blockTime: k.time, err: k.err }))
      case 'getTransaction': { const k = this.kept.get(first as string); return k ? describe(k) : null }
    }
    throw new Error(`Method not found: ${method}`)
  }

  #account(at: string, parsed: boolean) {
    const a = this.svm.getAccount(address(at))
    if (!a.exists) return null
    const data = new Uint8Array(a.data)
    const base = { lamports: Number(a.lamports), owner: String(a.programAddress), executable: a.executable, space: data.length }
    return parsed && data.length === 82 ? { ...base, data: { program: 'spl-token', parsed: { type: 'mint', info: { decimals: data[44], supply: String(read64(data, 36)) } } } } : { ...base, data: [encode64(data), 'base64'] }
  }
  #message(raw: Uint8Array) {
    const m = getCompiledTransactionMessageDecoder().decode(raw)
    if (m.version !== 'legacy') throw new Error('Unexpected version')
    const keys = m.staticAccounts.map(String)
    return { keys, steps: m.instructions.map((i): Step => ({ program: keys[i.programAddressIndex]!, accounts: (i.accountIndices ?? []).map((a) => keys[a]!), data: new Uint8Array(i.data ?? []) })) }
  }
  #fee(message: Uint8Array) {
    const { steps } = this.#message(message)
    const [units, price] = [2, 3].map((kind) => steps.find((s) => s.program.startsWith('ComputeBudget') && s.data[0] === kind)?.data)
    return FEE + (units && price ? (BigInt(new DataView(units.buffer, units.byteOffset).getUint32(1, true)) * read64(price, 1) + 999_999n) / 1_000_000n : 0n)
  }
  #boxes = (keys: string[]) => keys.flatMap((key, accountIndex) => {
    const a = this.svm.getAccount(address(key))
    if (!a.exists || a.data.length !== 165) return []
    const data = new Uint8Array(a.data)
    return [{ accountIndex, mint: encode58(data.slice(0, 32)), owner: encode58(data.slice(32, 64)), uiTokenAmount: { amount: String(read64(data, 64)) } }]
  })
  #send(raw: Uint8Array): string {
    const signature = encode58(raw.slice(1, 65))
    const { keys, steps } = this.#message(raw.slice(65))
    if (this.loses) return signature
    const [before, boxesBefore] = [keys.map((k) => this.balance(k)), this.#boxes(keys)]
    const transaction = getTransactionDecoder().decode(raw)
    // A real node tries the transaction first, and passes on only what works.
    const trial = this.svm.simulateTransaction(transaction)
    const run = trial instanceof FailedTransactionMetadata ? trial : this.svm.sendTransaction(transaction)
    if (run instanceof FailedTransactionMetadata) throw Object.assign(new Error('Transaction simulation failed'), { code: -32002, data: { err: problem(run) } })
    this.kept.set(signature, { slot: ++this.#height, time: Math.floor(Date.now() / 1000), err: null, fee: this.#fee(raw.slice(65)), keys, steps, before, after: keys.map((k) => this.balance(k)), boxesBefore, boxesAfter: this.#boxes(keys) })
    return signature
  }
}

/** The error in the form that nodes use: a name, or the number of the step that failed. */
function problem(run: FailedTransactionMetadata): unknown {
  const text = /err: (.*?), meta:/s.exec(run.toString())?.[1] ?? 'Unknown'
  const step = /^InstructionError\((\d+), (.*)\)$/s.exec(text)
  if (!step) return /^\w+$/.test(text) ? text : { [/^\w+/.exec(text)?.[0] ?? 'Unknown']: text }
  const custom = /^Custom\((\d+)\)$/.exec(step[2]!)
  return { InstructionError: [Number(step[1]), custom ? { Custom: Number(custom[1]) } : step[2]] }
}
function describe(k: Kept) {
  const parsed = k.steps.map((s) => {
    if (s.program === SYSTEM && s.data[0] === 2) return { program: 'system', programId: s.program, parsed: { type: 'transfer', info: { source: s.accounts[0], destination: s.accounts[1], lamports: Number(read64(s.data, 4)) } } }
    if (s.data[0] === 12 && s.program !== ASSOCIATED) return { program: 'spl-token', programId: s.program, parsed: { type: 'transferChecked', info: { source: s.accounts[0], mint: s.accounts[1], destination: s.accounts[2], authority: s.accounts[3], tokenAmount: { amount: String(read64(s.data, 1)) } } } }
    return { programId: s.program, accounts: s.accounts, data: encode58(s.data) }
  })
  return {
    slot: k.slot, blockTime: k.time, transaction: { message: { accountKeys: k.keys.map((pubkey) => ({ pubkey })), instructions: parsed } },
    meta: { err: k.err, fee: Number(k.fee), computeUnitsConsumed: 450, preBalances: k.before.map(Number), postBalances: k.after.map(Number), preTokenBalances: k.boxesBefore, postTokenBalances: k.boxesAfter, innerInstructions: [] },
  }
}
