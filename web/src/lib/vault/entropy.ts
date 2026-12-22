// The only place in the app that creates a new secret. See docs/threat-model.md, "Creating a wallet".
import { entropyToMnemonic } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'

export class EntropyError extends Error {
  override name = 'EntropyError'
}

const BYTES = { 12: 16, 24: 32 } as const
export type WordCount = keyof typeof BYTES

function draw(length: number): Uint8Array<ArrayBuffer> {
  const source = globalThis.crypto
  if (typeof source?.getRandomValues !== 'function') throw new EntropyError('The secure random generator is missing')
  const bytes = source.getRandomValues(new Uint8Array(length))
  if (bytes.length !== length || bytes.every((b) => b === 0)) throw new EntropyError('The secure random generator returned zeros')
  return bytes
}

/** Reads the system's cryptographic generator, and refuses to continue if it is missing or stuck. There is no fallback. */
export function secureRandom(length: number): Uint8Array<ArrayBuffer> {
  const bytes = draw(length)
  const second = draw(length)
  const stuck = bytes.every((b, i) => b === second[i])
  second.fill(0)
  if (stuck) throw new EntropyError('The secure random generator repeated itself')
  return bytes
}

export function newMnemonic(words: WordCount): string {
  const length = BYTES[words]
  if (!length) throw new EntropyError('Unsupported phrase length')
  const entropy = secureRandom(length)
  try { return entropyToMnemonic(entropy, wordlist) } finally { entropy.fill(0) }
}
