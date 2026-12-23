// A transaction together with everything that proves what it does. The wallet signs a plan only after it has read it back.
import { RawTx, SigHash, Transaction } from '@scure/btc-signer'
import { secp256k1 } from '@noble/curves/secp256k1.js'
import { bytesToHex, type Hex, hexToBytes, sha256 } from 'viem'
import { same } from '../bytes'
import type { Address } from '../types'
import { addressOf, type Branch, type Coin, publicKeyAt, scriptAt } from './coin'

type Raw = ReturnType<typeof RawTx.decode>
export type Plan = {
  /** The transaction without signatures. */
  tx: string
  /** For every input, the key that owns it, and the whole transaction it comes from. */
  inputs: { path: [Branch, number]; from: string }[]
  /** The output that comes back to this account, and the number of its key. */
  change: [output: number, index: number] | null
}
export type Input = { path: [Branch, number]; script: Uint8Array; value: bigint }
export type Reading = { raw: Raw; inputs: Input[]; to: Address; amount: bigint; fee: bigint }

const toHex = (bytes: Uint8Array) => bytesToHex(bytes).slice(2)
const fromHex = (text: string) => { if (!/^([0-9a-f]{2})+$/.test(text)) throw new Error('Expected hexadecimal digits'); return hexToBytes(`0x${text}` as Hex) }
export const parse = (hex: string): Raw => RawTx.decode(fromHex(hex))
const plain = (raw: Raw) => RawTx.encode({ ...raw, segwitFlag: false, witnesses: undefined })
/** The ID of a transaction, which signatures do not change. */
export const idOf = (raw: Raw) => toHex(sha256(sha256(plain(raw), 'bytes'), 'bytes').reverse())

/**
 * Payments out of Litecoin's private side (MWEB) are marked in a way that libraries do not know: a bit beside the one for signatures, and
 * more data before the lock time. The ID does not cover either of them, so both can be left out.
 */
export function withoutMweb(text: string): string {
  const b = fromHex(text)
  if (b[4] !== 0 || !(b[5]! & 8)) return text
  let at = 6
  const skip = (n: number) => { at += n; if (at > b.length - 4) throw new Error('Not a transaction') }
  const count = () => { const n = b[at]!; const size = n < 253 ? 0 : n === 253 ? 2 : 4; skip(1 + size); return size ? b.slice(at - size, at).reduceRight((sum, digit) => sum * 256 + digit, 0) : n }
  for (let n = count(); n > 0; n--) { skip(36); skip(count()); skip(4) }
  for (let n = count(); n > 0; n--) { skip(8); skip(count()) }
  return toHex(Uint8Array.of(...b.slice(0, 4), ...b.slice(6, at), ...b.slice(-4)))
}

type Request = { inputs: { txid: string; vout: number; path: [Branch, number]; from: string }[]; outputs: { script: Uint8Array; value: bigint }[]; change: Plan['change'] }
export function writePlan({ inputs, outputs, change }: Request): string {
  const raw = {
    version: 2, segwitFlag: false,
    // Valid at once. A height from a server would let that server hold the transaction back until later.
    lockTime: 0,
    // The sequence number allows a replacement with a higher fee.
    inputs: inputs.map((i) => ({ txid: fromHex(i.txid), index: i.vout, finalScriptSig: new Uint8Array(0), sequence: 0xffff_fffd })),
    outputs: outputs.map((o) => ({ amount: o.value, script: o.script })), witnesses: undefined,
  }
  const plan: Plan = { tx: toHex(RawTx.encode(raw)), inputs: inputs.map((i) => ({ path: i.path, from: i.from })), change }
  return JSON.stringify(plan)
}

/**
 * Finds out what a plan does, trusting nothing in it. Amounts come from the earlier transactions, whose hashes are part of the
 * transaction itself, so a server cannot hide a high fee. Change must go to a key of the same account.
 */
export function readPlan(coin: Coin, owner: string, text: string): Reading {
  const plan = JSON.parse(text) as Plan
  const raw = parse(plan.tx)
  const count = raw.inputs.length
  if (raw.version !== 2 || raw.lockTime !== 0 || raw.segwitFlag || !count || plan.inputs.length !== count) throw new Error('Unsupported transaction')
  const seen = new Set<string>()
  const inputs = raw.inputs.map((input, i): Input => {
    const { path, from } = plan.inputs[i]!
    const earlier = parse(from)
    const id = `${toHex(input.txid)}:${input.index}`
    const spent = earlier.outputs[input.index]
    if (idOf(earlier) !== toHex(input.txid) || !spent) throw new Error('An input does not match its transaction')
    if (seen.has(id) || input.finalScriptSig.length || input.sequence !== 0xffff_fffd) throw new Error('Unsupported transaction')
    if (![0, 1].includes(path[0]) || !same(spent.script, scriptAt(owner, path[0], path[1]))) throw new Error('Another account')
    seen.add(id)
    return { path, script: spent.script, value: spent.amount }
  })
  const back = plan.change ? raw.outputs[plan.change[0]] : undefined
  if (raw.outputs.length !== (plan.change ? 2 : 1)) throw new Error('Unsupported transaction')
  if (plan.change && !(back && same(back.script, scriptAt(owner, 1, plan.change[1])))) throw new Error('The change goes to another account')
  const target = raw.outputs.find((o) => o !== back)!
  const fee = inputs.reduce((n, i) => n + i.value, 0n) - raw.outputs.reduce((n, o) => n + o.amount, 0n)
  if (fee <= 0n || target.amount <= 0n) throw new Error('Unsupported transaction')
  if (JSON.stringify({ tx: toHex(plain(raw)), inputs: plan.inputs.map(({ path, from }) => ({ path: [path[0], path[1]], from })), change: plan.change && [plan.change[0], plan.change[1]] }) !== text) throw new Error('Unsupported transaction')
  return { raw, inputs, to: addressOf(coin, target.script), amount: target.amount, fee }
}

/** The hash that a signature of one input covers. */
function digest(tx: Transaction, input: Input, at: number) {
  // The script that belongs to a key hash: OP_DUP OP_HASH160 <20 bytes> OP_EQUALVERIFY OP_CHECKSIG.
  const code = Uint8Array.of(0x76, 0xa9, 0x14, ...input.script.slice(2), 0x88, 0xac)
  return tx.preimageWitnessV0(at, code, SigHash.ALL, input.value)
}
const open = (raw: Raw) => Transaction.fromRaw(plain(raw), { allowUnknownOutputs: true })

/** `keyAt` gives the private key of a path. It is wiped after its signature. */
export function signPlan(reading: Reading, keyAt: (path: [Branch, number]) => Uint8Array): string {
  const tx = open(reading.raw)
  const witnesses = reading.inputs.map((input, i) => {
    const key = keyAt(input.path)
    try {
      const signature = secp256k1.sign(digest(tx, input, i), key, { prehash: false, lowS: true, format: 'der' })
      return [Uint8Array.of(...signature, SigHash.ALL), secp256k1.getPublicKey(key, true)]
    } finally { key.fill(0) }
  })
  return toHex(RawTx.encode({ ...reading.raw, segwitFlag: true, witnesses }))
}

/** Confirms that the vault signed the same transaction with the right keys. Returns the transaction's ID. */
export function verifySigned(coin: Coin, owner: string, text: string, signed: string): string {
  const reading = readPlan(coin, owner, text)
  const raw = parse(signed)
  if (!same(plain(raw), plain(reading.raw)) || raw.witnesses?.length !== reading.inputs.length) throw new Error('The signed transaction differs')
  const tx = open(reading.raw)
  reading.inputs.forEach((input, i) => {
    const [signature, key, ...rest] = raw.witnesses![i]!
    if (!signature || !key || rest.length || signature.at(-1) !== SigHash.ALL || !same(key, publicKeyAt(owner, ...input.path))) throw new Error('Signed by the wrong account')
    if (!secp256k1.verify(signature.slice(0, -1), digest(tx, input, i), key, { prehash: false, lowS: true, format: 'der' })) throw new Error('Signed by the wrong account')
  })
  return idOf(raw)
}
