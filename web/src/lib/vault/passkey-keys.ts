// Makes a wallet from a passkey. See docs/threat-model.md, "A wallet from a passkey".
// The secret comes from the password manager, the handle from this device. The Android app does exactly the same.
import { hkdf } from '@noble/hashes/hkdf.js'
import { sha256 } from '@noble/hashes/sha2.js'
import { entropyToMnemonic } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'

/**
 * no-secret: the password manager keeps the passkey, but gives no secret for it (the PRF extension of WebAuthn).
 * device-only: the passkey stays on this device, so it would be no backup.
 * changed: reading the passkey again gave another wallet.
 * broken: anything that a correct answer never contains.
 */
export type PasskeyProblem = 'no-secret' | 'device-only' | 'changed' | 'broken'
export class PasskeyError extends Error {
  override name = 'PasskeyError'
  readonly problem: PasskeyProblem
  constructor(problem: PasskeyProblem) { super(problem); this.problem = problem }
}
/** Where a passkey is kept, as the password manager says. */
export type Backup = 'cloud' | 'pending' | 'device'
export type PasskeySecret = { secret: Uint8Array<ArrayBuffer>; handle: Uint8Array<ArrayBuffer> }

export const PRF_INPUT = 'kuncira/1/wallet'
export const HANDLE_SIZE = 64
const SECRET_SIZE = 32
const allEqual = (bytes: Uint8Array) => bytes.every((b) => b === bytes[0])

/** HKDF-SHA256 of RFC 5869. Each use has its own name, so that one key says nothing about another. */
function derive({ secret, handle }: PasskeySecret, name: string, length: number): Uint8Array<ArrayBuffer> {
  if (secret.length !== SECRET_SIZE || allEqual(secret)) throw new PasskeyError('no-secret')
  if (handle.length !== HANDLE_SIZE || allEqual(handle)) throw new PasskeyError('broken')
  return hkdf(sha256, secret, handle, new TextEncoder().encode(name), length) as Uint8Array<ArrayBuffer>
}

export const passkeyEntropy = (passkey: PasskeySecret) => derive(passkey, 'kuncira/1/phrase', 16)
export const passkeyVaultKey = (passkey: PasskeySecret) => derive(passkey, 'kuncira/1/vault', 32)
export function passkeyPhrase(passkey: PasskeySecret): string {
  const entropy = passkeyEntropy(passkey)
  try { return entropyToMnemonic(entropy, wordlist) } finally { entropy.fill(0) }
}

export function readBackup(data: Uint8Array, site: string): Backup {
  const siteHash = sha256(new TextEncoder().encode(site))
  const flags = data[32]
  if (data.length < 37 || flags === undefined || !siteHash.every((b, i) => b === data[i])) throw new PasskeyError('broken')
  const has = (bit: number) => ((flags >> bit) & 1) === 1
  const [present, checked, movable, saved] = [has(0), has(2), has(3), has(4)]
  if (!present || !checked || (saved && !movable)) throw new PasskeyError('broken')
  return saved ? 'cloud' : movable ? 'pending' : 'device'
}
