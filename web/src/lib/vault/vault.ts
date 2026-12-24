// Holds the decrypted secret. It runs inside a Web Worker, so the page itself never sees a private key.
import { mnemonicToEntropy, entropyToMnemonic, mnemonicToSeedSync } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'
import type { Hex } from 'viem'
import type { Family } from '../chain/networks'
import { newMnemonic, type WordCount } from './entropy'
import { passkeyEntropy, PasskeyError, type PasskeySecret, passkeyVaultKey } from './passkey-keys'
import { checkPhrase } from './phrase'
import { judgePassword } from './password'
import { type AccountAddresses, FAMILIES, SIGNERS, signCall, signMessage, signTypedData } from './signers'
import { deriveKey, fromBase64, newKdf, open, type PasskeyRecord, type PasswordRecord, seal, sealingKey, toBase64, type VaultRecord, WrongPassword } from './seal'

export interface VaultStore {
  read(): Promise<VaultRecord | undefined>
  write(record: VaultRecord): Promise<void>
  clear(): Promise<void>
}
export class VaultLocked extends Error {
  override name = 'VaultLocked'
}
function requirePassword(text: string) {
  if (['short', 'simple'].includes(judgePassword(text))) throw new Error('Password too short or too simple')
}
const encode = (value: unknown) => new TextEncoder().encode(JSON.stringify(value))

export class Vault {
  #key: CryptoKey | null = null
  #seed: Uint8Array | null = null
  #deadline = 0
  #timer: ReturnType<typeof setTimeout> | undefined
  #writes: Promise<unknown> = Promise.resolve()
  readonly store: VaultStore
  readonly onLock: () => void
  idleMs: number

  constructor(store: VaultStore, onLock: () => void = () => {}, idleMs = 5 * 60_000) {
    this.store = store
    this.onLock = onLock
    this.idleMs = idleMs
  }

  async exists() { return (await this.store.read()) !== undefined }
  /** The name of the passkey that opens this wallet. Null means a password. */
  async passkeyId() { const record = await this.store.read(); return record?.version === 2 ? record.passkey.id : null }
  newPhrase(words: WordCount) { return newMnemonic(words) }

  /** Saves a verified or imported phrase. It refuses to replace a wallet that already exists. */
  async create(phrase: string, password: string, state: unknown) {
    const checked = checkPhrase(phrase)
    if (checked.problem) throw new Error(`Invalid phrase: ${checked.problem}`)
    requirePassword(password)
    if (await this.exists()) throw new Error('A wallet already exists')
    const kdf = newKdf()
    const key = await deriveKey(password, kdf)
    const entropy = Uint8Array.from(mnemonicToEntropy(checked.phrase, wordlist))
    const record: PasswordRecord = { version: 1, kdf, secret: await seal(key, 'secret', entropy), state: await seal(key, 'state', encode(state)) }
    await this.store.write(record)
    this.#open(key, entropy)
  }

  /** Saves a wallet that is made from a passkey, new or restored. The passkey has to be read back before, see passkey.ts. */
  async createFromPasskey(id: string, passkey: PasskeySecret, state: unknown) {
    const entropy = passkeyEntropy(passkey)
    if (await this.exists()) throw new Error('A wallet already exists')
    const key = await sealingKey(passkeyVaultKey(passkey))
    await this.store.write({ version: 2, passkey: { id, handle: toBase64(passkey.handle) }, state: await seal(key, 'passkey-state', encode(state)) })
    passkey.secret.fill(0)
    this.#open(key, entropy)
  }

  async unlockWithPasskey(secret: Uint8Array<ArrayBuffer>): Promise<unknown> {
    const { key, passkey, record } = await this.#passkey(secret)
    const state: unknown = JSON.parse(new TextDecoder().decode(await open(key, 'passkey-state', record.state)))
    this.#open(key, passkeyEntropy(passkey))
    secret.fill(0)
    return state
  }

  /** Asks for the passkey again before showing the phrase. */
  async revealWithPasskey(secret: Uint8Array<ArrayBuffer>): Promise<string> {
    this.#require()
    const { passkey } = await this.#passkey(secret)
    const entropy = passkeyEntropy(passkey)
    secret.fill(0)
    try { return entropyToMnemonic(entropy, wordlist) } finally { entropy.fill(0) }
  }

  async unlock(password: string): Promise<unknown> {
    const record = await this.#passwordRecord()
    const key = await deriveKey(password, record.kdf)
    const entropy = await open(key, 'secret', record.secret)
    const state: unknown = JSON.parse(new TextDecoder().decode(await open(key, 'state', record.state)))
    this.#open(key, entropy)
    return state
  }

  /** Asks for the password again before showing the phrase. */
  async reveal(password: string): Promise<string> {
    this.#require()
    const record = await this.#passwordRecord()
    const entropy = await open(await deriveKey(password, record.kdf), 'secret', record.secret)
    try { return entropyToMnemonic(entropy, wordlist) } finally { entropy.fill(0) }
  }

  async changePassword(current: string, next: string) {
    this.#require()
    requirePassword(next)
    await this.#exclusive(async () => {
      const record = await this.#passwordRecord()
      const old = await deriveKey(current, record.kdf)
      const [secret, state] = [await open(old, 'secret', record.secret), await open(old, 'state', record.state)]
      const kdf = newKdf()
      const key = await deriveKey(next, kdf)
      await this.store.write({ version: 1, kdf, secret: await seal(key, 'secret', secret), state: await seal(key, 'state', state) })
      this.#open(key, secret)
    })
  }

  async saveState(state: unknown) {
    const { key } = this.#require()
    const plain = encode(state)
    await this.#exclusive(async () => {
      const record = await this.#record()
      await this.store.write({ ...record, state: await seal(key, record.version === 2 ? 'passkey-state' : 'state', plain) })
    })
  }

  addresses(count: number): AccountAddresses[] {
    const { seed } = this.#require()
    const all = FAMILIES.map((f) => [f, SIGNERS[f].addresses(seed, count)] as const)
    return Array.from({ length: count }, (_, i) => Object.fromEntries(all.map(([f, list]) => [f, list[i]])) as AccountAddresses)
  }

  /** Signs exactly the bytes that the confirmation screen decoded. */
  async sign(family: Family, account: number, unsigned: string): Promise<string> {
    const { seed } = this.#require()
    return SIGNERS[family].sign(seed, account, unsigned)
  }

  /** Signs a text of an app with the EVM account. It can never become a transaction. */
  async signMessage(account: number, message: Hex): Promise<Hex> {
    const { seed } = this.#require()
    return signMessage(seed, account, message)
  }
  /** Signs a call of a contract with the EVM account. It refuses transfers, which have their own way. */
  async signCall(account: number, unsigned: Hex): Promise<Hex> {
    const { seed } = this.#require()
    return signCall(seed, account, unsigned)
  }
  /** Signs structured data of an app with the EVM account, exactly as the confirmation screen lists it. */
  async signTypedData(account: number, text: string): Promise<Hex> {
    const { seed } = this.#require()
    return signTypedData(seed, account, text)
  }

  setIdle(minutes: number) {
    this.idleMs = Math.min(Math.max(minutes, 1), 60) * 60_000
    if (this.#key) this.#schedule()
  }

  /** Called on user activity. A sleeping computer pauses timers, so the clock is checked too. */
  touch() {
    if (!this.#key) return false
    if (Date.now() > this.#deadline) { this.lock(); return false }
    this.#schedule()
    return true
  }

  lock() {
    clearTimeout(this.#timer)
    const wasOpen = this.#key !== null
    this.#seed?.fill(0)
    this.#key = this.#seed = null
    if (wasOpen) this.onLock()
  }

  async erase() { this.lock(); await this.#exclusive(() => this.store.clear()) }

  #open(key: CryptoKey, entropy: Uint8Array) {
    this.#seed = mnemonicToSeedSync(entropyToMnemonic(entropy, wordlist))
    entropy.fill(0)
    this.#key = key
    this.#schedule()
  }
  #schedule() {
    clearTimeout(this.#timer)
    this.#deadline = Date.now() + this.idleMs
    this.#timer = setTimeout(() => this.lock(), this.idleMs)
  }
  #require() {
    if (this.#key && Date.now() > this.#deadline) this.lock()
    if (!this.#key || !this.#seed) throw new VaultLocked('The wallet is locked')
    return { key: this.#key, seed: this.#seed }
  }
  async #passwordRecord(): Promise<PasswordRecord> {
    const record = await this.#record()
    if (record.version !== 1) throw new Error('This wallet has no password')
    return record
  }
  /** Proves with the stored data that this is the passkey of the wallet, and not another one of the same person. */
  async #passkey(secret: Uint8Array<ArrayBuffer>): Promise<{ key: CryptoKey; passkey: PasskeySecret; record: PasskeyRecord }> {
    const record = await this.#record()
    if (record.version !== 2) throw new Error('This wallet has a password')
    const passkey = { secret, handle: fromBase64(record.passkey.handle) }
    const key = await sealingKey(passkeyVaultKey(passkey))
    try { await open(key, 'passkey-state', record.state) } catch { throw new PasskeyError('changed') }
    return { key, passkey, record }
  }
  async #record() {
    const record = await this.store.read()
    if (!record) throw new Error('No wallet')
    if (record.version !== 1 && record.version !== 2) throw new Error('This wallet was made by a newer version')
    return record
  }
  #exclusive<T>(work: () => Promise<T>): Promise<T> {
    const next = this.#writes.then(work, work)
    this.#writes = next.catch(() => {})
    return next
  }
}
export { WrongPassword }
