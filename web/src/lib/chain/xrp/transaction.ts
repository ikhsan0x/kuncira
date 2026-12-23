// The bytes of a payment in XRP. Every field begins with its number, and the fields always have the same order.
import { ripemd160 } from '@noble/hashes/legacy.js'
import { sha256, sha512 } from '@noble/hashes/sha2.js'
import { secp256k1 } from '@noble/curves/secp256k1.js'
import { bytesToHex, type Hex, hexToBytes } from 'viem'
import type { Address } from '../types'
import { formatAccount, parseAccount } from './address'

export type Payment = {
  account: Address; to: Address
  /** In drops, a millionth of an XRP. */
  amount: bigint; fee: bigint
  /** Every number works only once. */
  sequence: number
  /** The last ledger that can take the payment. */
  last: number
  tag?: number
}
const four = (n: number) => { if (!Number.isInteger(n) || n < 0 || n > 0xffff_ffff) throw new Error('Out of range'); return [n >>> 24, (n >>> 16) & 255, (n >>> 8) & 255, n & 255] }
/** XRP itself has the highest bit unset, and the next one says that it is not negative. */
const drops = (n: bigint) => { if (n <= 0n || n > 100_000_000_000_000_000n) throw new Error('Out of range'); return [...four(Number(n >> 32n) + 0x4000_0000), ...four(Number(n & 0xffff_ffffn))] }

/** `proof` puts the public key and the signature into their place, before the accounts. */
function write({ account, to, amount, fee, sequence, last, tag }: Payment, proof: number[] = []): Uint8Array {
  return Uint8Array.of(
    0x12, 0, 0, // a payment
    0x22, 0x80, 0, 0, 0, // only the one signature that has the smaller value is valid
    0x24, ...four(sequence), ...(tag === undefined ? [] : [0x2e, ...four(tag)]), 0x20, 0x1b, ...four(last),
    0x61, ...drops(amount), 0x68, ...drops(fee), ...proof, 0x81, 20, ...parseAccount(account), 0x83, 20, ...parseAccount(to),
  )
}
export const encodePayment = (p: Payment): string => bytesToHex(write(p)).slice(2)

/** Reads a payment back, and refuses everything that this wallet would not write itself. */
export function decodePayment(unsigned: string): Payment {
  const b = hexToBytes(`0x${unsigned}` as Hex)
  const tagged = b[13] === 0x2e
  const at = tagged ? 5 : 0
  if (b.length !== 81 + at) throw new Error('Unsupported transaction')
  const view = new DataView(b.buffer, b.byteOffset)
  const amount = (from: number) => view.getBigUint64(from) & 0x3fff_ffff_ffff_ffffn
  const payment: Payment = {
    account: formatAccount(b.slice(39 + at, 59 + at)), to: formatAccount(b.slice(61 + at)), amount: amount(20 + at), fee: amount(29 + at), sequence: view.getUint32(9), last: view.getUint32(15 + at), ...(tagged ? { tag: view.getUint32(14) } : {}),
  }
  if (encodePayment(payment) !== unsigned) throw new Error('Unsupported transaction')
  return payment
}

const half = (prefix: string, bytes: Uint8Array) => sha512(Uint8Array.of(...new TextEncoder().encode(prefix), 0, ...bytes)).slice(0, 32)
export const accountOfKey = (publicKey: Uint8Array): Address => formatAccount(ripemd160(sha256(publicKey)))
const keyField = (publicKey: Uint8Array) => [0x73, publicKey.length, ...publicKey]
const digest = (p: Payment, publicKey: Uint8Array) => half('STX', write(p, keyField(publicKey)))

export function signPayment(unsigned: string, key: Uint8Array): string {
  const payment = decodePayment(unsigned)
  const publicKey = secp256k1.getPublicKey(key, true)
  if (accountOfKey(publicKey) !== payment.account) throw new Error('Another account')
  const signature = secp256k1.sign(digest(payment, publicKey), key, { prehash: false, lowS: true, format: 'der' })
  return bytesToHex(write(payment, [...keyField(publicKey), 0x74, signature.length, ...signature])).slice(2).toUpperCase()
}

export const hashOf = (signed: string): string => bytesToHex(half('TXN', hexToBytes(`0x${signed}` as Hex))).slice(2).toUpperCase()

/** Confirms that the vault signed exactly these bytes with the account's key. Returns the transaction's ID. */
export function verifySigned(unsigned: string, signed: string): string {
  const payment = decodePayment(unsigned)
  const b = hexToBytes(`0x${signed.toLowerCase()}` as Hex)
  const at = 38 + (payment.tag === undefined ? 0 : 5)
  const publicKey = b.slice(at + 1, at + 34)
  const signature = b.slice(at + 36, at + 36 + b[at + 35]!)
  if (bytesToHex(write(payment, [...keyField(publicKey), 0x74, signature.length, ...signature])).slice(2) !== signed.toLowerCase()) throw new Error('The signed transaction differs')
  if (accountOfKey(publicKey) !== payment.account || !secp256k1.verify(signature, digest(payment, publicKey), publicKey, { prehash: false, lowS: true, format: 'der' })) throw new Error('Signed by the wrong account')
  return hashOf(signed)
}
