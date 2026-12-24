import { hmac } from '@noble/hashes/hmac.js'
import { pbkdf2 } from '@noble/hashes/pbkdf2.js'
import { sha512 } from '@noble/hashes/sha2.js'
import { validateMnemonic } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'
import accounts from '../../../../shared/test-vectors/accounts.json'
import bip39 from '../../../../shared/test-vectors/bip39.json'
import passkey from '../../../../shared/test-vectors/passkey.json'

export type PhraseProblem = 'empty' | 'word' | 'length' | 'checksum' | 'ton' | 'public'
export const normalizePhrase = (text: string) => text.normalize('NFKD').trim().toLowerCase().split(/\s+/).filter(Boolean).join(' ')

// Bots watch the addresses of published phrases and empty them within seconds.
const PUBLISHED = new Set([...accounts.vectors, ...bip39.vectors, ...passkey.vectors].map((v) => v.mnemonic))
const isOneWordRepeated = (words: string[]) => new Set(words.slice(0, -1)).size === 1

/** TON wallets such as Tonkeeper use the same words with another check. Such a phrase would open another, empty wallet here. */
function isTonPhrase(phrase: string) {
  const text = (s: string) => new TextEncoder().encode(s)
  return pbkdf2(sha512, hmac(sha512, text(phrase), new Uint8Array(0)), text('TON seed version'), { c: 390, dkLen: 64 })[0] === 0
}

export function checkPhrase(text: string): { phrase: string; words: number; problem?: PhraseProblem; unknown?: string } {
  const phrase = normalizePhrase(text)
  const words = phrase ? phrase.split(' ') : []
  const result = { phrase, words: words.length }
  if (words.length === 0) return { ...result, problem: 'empty' }
  const unknown = words.find((w) => !wordlist.includes(w))
  if (unknown) return { ...result, problem: 'word', unknown }
  if (![12, 15, 18, 21, 24].includes(words.length)) return { ...result, problem: 'length' }
  if (!validateMnemonic(phrase, wordlist)) return { ...result, problem: words.length === 24 && isTonPhrase(phrase) ? 'ton' : 'checksum' }
  if (PUBLISHED.has(phrase) || isOneWordRepeated(words)) return { ...result, problem: 'public' }
  return result
}
