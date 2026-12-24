// Password-based encryption for data at rest: Argon2id, then AES-256-GCM with a fresh nonce for every write.
import { argon2id } from 'hash-wasm'
import { secureRandom } from './entropy'

export type Kdf = { name: 'argon2id'; memory: number; iterations: number; parallelism: number; salt: string }
export type Box = { nonce: string; data: string }
export type PasswordRecord = { version: 1; kdf: Kdf; secret: Box; state: Box }
/** A wallet from a passkey keeps no secret here at all. The password manager gives it again each time the wallet is opened. */
export type PasskeyRecord = { version: 2; passkey: { id: string; handle: string }; state: Box }
export type VaultRecord = PasswordRecord | PasskeyRecord
type Part = 'secret' | 'state' | 'passkey-state'
export class WrongPassword extends Error {
  override name = 'WrongPassword'
}

const COST = { memory: 64 * 1024, iterations: 3, parallelism: 1 } // memory in KiB
export const toBase64 = (b: Uint8Array) => btoa(String.fromCharCode(...b))
export const fromBase64 = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0))
const context = (part: Part) => new TextEncoder().encode(`kuncira/1/${part}`)

export const newKdf = (): Kdf => ({ name: 'argon2id', ...COST, salt: toBase64(secureRandom(16)) })

export async function deriveKey(password: string, kdf: Kdf): Promise<CryptoKey> {
  const raw = (await argon2id({
    password: password.normalize('NFKC'), salt: fromBase64(kdf.salt), memorySize: kdf.memory, iterations: kdf.iterations,
    parallelism: kdf.parallelism, hashLength: 32, outputType: 'binary',
  })) as Uint8Array<ArrayBuffer>
  return sealingKey(raw)
}
/** Takes the bytes over and erases them. */
export async function sealingKey(raw: Uint8Array<ArrayBuffer>): Promise<CryptoKey> {
  try { return await crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']) } finally { raw.fill(0) }
}

export async function seal(key: CryptoKey, part: Part, plain: Uint8Array<ArrayBuffer>): Promise<Box> {
  const nonce = secureRandom(12)
  const data = await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: context(part) }, key, plain)
  return { nonce: toBase64(nonce), data: toBase64Large(new Uint8Array(data)) }
}

export async function open(key: CryptoKey, part: Part, box: Box): Promise<Uint8Array<ArrayBuffer>> {
  try {
    return new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-GCM', iv: fromBase64(box.nonce), additionalData: context(part) }, key, fromBase64(box.data)))
  } catch { throw new WrongPassword('Wrong password or damaged data') }
}

function toBase64Large(bytes: Uint8Array): string {
  let text = ''
  for (let i = 0; i < bytes.length; i += 8192) text += String.fromCharCode(...bytes.subarray(i, i + 8192))
  return btoa(text)
}
