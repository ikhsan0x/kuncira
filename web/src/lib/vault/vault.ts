// Holds the decrypted secret. It runs inside a Web Worker, so the page itself never sees a private key.
import { mnemonicToEntropy, entropyToMnemonic, mnemonicToSeedSync } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'
import { type Hex, parseTransaction, serializeTransaction } from 'viem'
import { HDKey, hdKeyToAccount } from 'viem/accounts'
import { newMnemonic, type WordCount } from './entropy'
import { checkPhrase } from './phrase'
import { judgePassword } from './password'
import { deriveKey, newKdf, open, seal, type VaultRecord, WrongPassword } from './seal'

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
  #root: HDKey | null = null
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
    const record: VaultRecord = { version: 1, kdf, secret: await seal(key, 'secret', entropy), state: await seal(key, 'state', encode(state)) }
    await this.store.write(record)
    this.#open(key, entropy)
  }

  async unlock(password: string): Promise<unknown> {
    const record = await this.#record()
    const key = await deriveKey(password, record.kdf)
    const entropy = await open(key, 'secret', record.secret)
    const state: unknown = JSON.parse(new TextDecoder().decode(await open(key, 'state', record.state)))
    this.#open(key, entropy)
    return state
  }

  /** Asks for the password again before showing the phrase. */
  async reveal(password: string): Promise<string> {
    this.#require()
    const record = await this.#record()
    const entropy = await open(await deriveKey(password, record.kdf), 'secret', record.secret)
    try { return entropyToMnemonic(entropy, wordlist) } finally { entropy.fill(0) }
  }

  async changePassword(current: string, next: string) {
    this.#require()
    requirePassword(next)
    await this.#exclusive(async () => {
      const record = await this.#record()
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
      await this.store.write({ ...record, state: await seal(key, 'state', plain) })
    })
  }

  addresses(count: number): string[] {
    const { root } = this.#require()
    return Array.from({ length: count }, (_, i) => hdKeyToAccount(root, { addressIndex: i }).address)
  }

  /** Signs exactly the bytes that the confirmation screen decoded. */
  async sign(unsigned: Hex, accountIndex: number): Promise<Hex> {
    const { root } = this.#require()
    const tx = parseTransaction(unsigned)
    if (tx.type !== 'eip1559' || !tx.to || !tx.chainId) throw new Error('Unsupported transaction')
    if (serializeTransaction(tx) !== unsigned) throw new Error('The transaction changed while decoding')
    return hdKeyToAccount(root, { addressIndex: accountIndex }).signTransaction(tx)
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
    this.#root?.wipePrivateData()
    this.#key = this.#root = null
    if (wasOpen) this.onLock()
  }

  async erase() { this.lock(); await this.#exclusive(() => this.store.clear()) }

  #open(key: CryptoKey, entropy: Uint8Array) {
    const seed = mnemonicToSeedSync(entropyToMnemonic(entropy, wordlist))
    this.#root = HDKey.fromMasterSeed(seed)
    seed.fill(0)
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
    if (!this.#key || !this.#root) throw new VaultLocked('The wallet is locked')
    return { key: this.#key, root: this.#root }
  }
  async #record() {
    const record = await this.store.read()
    if (!record) throw new Error('No wallet')
    if (record.version !== 1) throw new Error('This wallet was made by a newer version')
    return record
  }
  #exclusive<T>(work: () => Promise<T>): Promise<T> {
    const next = this.#writes.then(work, work)
    this.#writes = next.catch(() => {})
    return next
  }
}
export { WrongPassword }
