import { type Hex, recoverAddress } from 'viem'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { newMnemonic } from '../src/lib/vault/entropy'
import { PasskeyError } from '../src/lib/vault/passkey-keys'
import { secureRandom } from '../src/lib/vault/entropy'
import type { PasskeyRecord, PasswordRecord, VaultRecord } from '../src/lib/vault/seal'
import { Vault, VaultLocked, type VaultStore, WrongPassword } from '../src/lib/vault/vault'
import txs from '../../shared/test-vectors/transactions.json'
import tronVectors from '../../shared/test-vectors/tron.json'
import accounts from '../../shared/test-vectors/accounts.json'
import calls from '../../shared/test-vectors/calls.json'
import messages from '../../shared/test-vectors/messages.json'
import typed from '../../shared/test-vectors/typed-data.json'

const published = vi.hoisted(() => ({ allow: false }))
vi.mock('../src/lib/vault/phrase', async (original) => {
  const real = await original<typeof import('../src/lib/vault/phrase')>()
  return { ...real, checkPhrase: (t: string) => { const r = real.checkPhrase(t); return published.allow && r.problem === 'public' ? { phrase: r.phrase, words: r.words } : r } }
})

const PASSWORD = 'kopi hujan sore 77'
class Memory implements VaultStore {
  record: VaultRecord | undefined
  async read() { return structuredClone(this.record) }
  async write(r: VaultRecord) { this.record = structuredClone(r) }
  async clear() { this.record = undefined }
  get sealed() { return this.record as PasswordRecord }
}
let store: Memory
beforeEach(() => { store = new Memory(); published.allow = false })

// Argon2id is slow on purpose, and slower still on a busy computer.
describe('vault', { timeout: 30_000 }, () => {
  it('creates, locks and unlocks', async () => {
    const vault = new Vault(store)
    const phrase = vault.newPhrase(12)
    await vault.create(phrase, PASSWORD, { accounts: ['Utama'] })
    const [address] = vault.addresses(1)
    vault.lock()
    expect(() => vault.addresses(1)).toThrow(VaultLocked)
    await expect(vault.reveal(PASSWORD)).rejects.toThrow(VaultLocked)
    await expect(vault.unlock('salah salah salah')).rejects.toThrow(WrongPassword)
    expect(await vault.unlock(PASSWORD)).toEqual({ accounts: ['Utama'] })
    expect(vault.addresses(1)).toEqual([address])
    expect(await vault.reveal(PASSWORD)).toBe(phrase)
    await expect(vault.reveal('salah salah salah')).rejects.toThrow(WrongPassword)
  })
  it('stores nothing readable', async () => {
    const vault = new Vault(store)
    const phrase = newMnemonic(24)
    await vault.create(phrase, PASSWORD, { note: 'rahasia-state' })
    // Without the names of the fields, because three of them are words that a phrase can have: version, memory and secret.
    const raw = JSON.stringify(store.record).replace(/"\w+":/g, '')
    for (const word of [...phrase.split(' ').filter((w) => w.length > 5), 'rahasia-state', PASSWORD, vault.addresses(1)[0]!]) expect(raw).not.toContain(word)
    expect(store.sealed.kdf).toMatchObject({ name: 'argon2id', memory: 65536, iterations: 3 })
  })
  it('uses a fresh nonce for every write and a fresh salt for every password', async () => {
    const vault = new Vault(store)
    await vault.create(newMnemonic(12), PASSWORD, 0)
    const nonces = new Set([store.sealed.secret.nonce, store.record!.state.nonce])
    for (let i = 1; i <= 20; i++) { await vault.saveState(i); nonces.add(store.record!.state.nonce) }
    expect(nonces.size).toBe(22)
    const salt = store.sealed.kdf.salt
    await vault.changePassword(PASSWORD, 'password baru yang panjang')
    expect(store.sealed.kdf.salt).not.toBe(salt)
    vault.lock()
    await expect(vault.unlock(PASSWORD)).rejects.toThrow(WrongPassword)
    expect(await vault.unlock('password baru yang panjang')).toBe(20)
  })
  it('keeps the newest state when saves overlap', async () => {
    const vault = new Vault(store)
    await vault.create(newMnemonic(12), PASSWORD, 0)
    await Promise.all(Array.from({ length: 10 }, (_, i) => vault.saveState(i)))
    vault.lock()
    expect(await vault.unlock(PASSWORD)).toBe(9)
  })
  it('detects damaged or swapped data', async () => {
    const vault = new Vault(store)
    await vault.create(newMnemonic(12), PASSWORD, {})
    vault.lock()
    const good = structuredClone(store.sealed)
    store.record = { ...good, secret: good.state, state: good.secret }
    await expect(vault.unlock(PASSWORD)).rejects.toThrow(WrongPassword)
  })
  it('refuses weak input and never replaces a wallet', async () => {
    const vault = new Vault(store)
    await expect(vault.create(newMnemonic(12), 'pendek', {})).rejects.toThrow('too short')
    await expect(vault.create(accounts.vectors[0]!.mnemonic, PASSWORD, {})).rejects.toThrow('public')
    expect(store.record).toBeUndefined()
    await vault.create(newMnemonic(12), PASSWORD, {})
    const before = structuredClone(store.record)
    await expect(vault.create(newMnemonic(12), PASSWORD, {})).rejects.toThrow('already exists')
    expect(store.record).toEqual(before)
  })
  it('locks when idle, also after the computer slept', async () => {
    const onLock = vi.fn()
    const vault = new Vault(store, onLock, 1000)
    await vault.create(newMnemonic(12), PASSWORD, {})
    const now = Date.now()
    const clock = vi.spyOn(Date, 'now').mockReturnValue(now + 5000)
    expect(() => vault.addresses(1)).toThrow(VaultLocked)
    clock.mockRestore()
    expect(onLock).toHaveBeenCalledOnce()
    await vault.unlock(PASSWORD)
    await new Promise((r) => setTimeout(r, 1100))
    expect(onLock).toHaveBeenCalledTimes(2)
    expect(vault.touch()).toBe(false)
  })
  it('derives accounts and signs exactly like the shared vectors', async () => {
    published.allow = true
    for (const v of accounts.vectors) {
      const vault = new Vault(new Memory())
      await vault.create(v.mnemonic, PASSWORD, {})
      const list = vault.addresses(10)
      for (const a of v.accounts) expect(list[a.index]?.evm).toBe(a.address)
      if (list[0]?.evm !== txs.from) continue
      for (const t of txs.vectors) expect(await vault.sign('evm', 0, t.unsigned), t.name).toBe(t.signed)
    }
  })
  it('derives and signs for TRON like the shared vectors', async () => {
    published.allow = true
    for (const v of tronVectors.accounts) {
      const vault = new Vault(new Memory())
      await vault.create(v.mnemonic, PASSWORD, {})
      const list = vault.addresses(10)
      for (const a of v.accounts) expect(list[a.index]?.tron).toBe(a.address)
      if (list[0]?.tron !== tronVectors.vectors[0]!.transaction.owner) continue
      for (const t of tronVectors.vectors) expect(await vault.sign('tron', 0, t.unsigned), t.name).toContain(t.signature.slice(2))
      await expect(vault.sign('tron', 1, tronVectors.vectors[0]!.unsigned)).rejects.toThrow('Another account')
    }
  })
  it('makes the same wallet from a passkey again, and keeps no secret of it', async () => {
    const passkey = () => ({ secret: secret.slice(), handle: handle.slice() })
    const [secret, handle] = [secureRandom(32), secureRandom(64)]
    const vault = new Vault(store)
    const given = passkey()
    await vault.createFromPasskey('abc', given, { note: 'rahasia-state' })
    expect(given.secret.every((b) => b === 0)).toBe(true)
    expect(await vault.passkeyId()).toBe('abc')
    const list = vault.addresses(2)
    const phrase = await vault.revealWithPasskey(secret.slice())
    expect(phrase.split(' ')).toHaveLength(12)
    const record = store.record as PasskeyRecord
    expect(Object.keys(record).sort()).toEqual(['passkey', 'state', 'version'])
    const raw = JSON.stringify(record)
    for (const word of [btoa(String.fromCharCode(...secret)), 'rahasia-state', phrase, list[0]!.evm]) expect(raw).not.toContain(word)
    await vault.saveState({ note: 'baru' })
    vault.lock()

    await expect(vault.unlockWithPasskey(secureRandom(32))).rejects.toThrow(PasskeyError)
    await expect(vault.unlock(PASSWORD)).rejects.toThrow('no password')
    await expect(vault.revealWithPasskey(secret.slice())).rejects.toThrow(VaultLocked)
    expect(await vault.unlockWithPasskey(secret.slice())).toEqual({ note: 'baru' })
    expect(vault.addresses(2)).toEqual(list)
    await expect(vault.changePassword(PASSWORD, 'password baru yang panjang')).rejects.toThrow('no password')
    await expect(vault.createFromPasskey('abc', passkey(), {})).rejects.toThrow('already exists')

    // Another device, and the same words typed in by hand.
    const other = new Vault(new Memory())
    await other.createFromPasskey('abc', passkey(), {})
    expect(other.addresses(2)).toEqual(list)
    const typed = new Vault(new Memory())
    await typed.create(phrase, PASSWORD, {})
    expect(typed.addresses(2)).toEqual(list)
    await expect(typed.unlockWithPasskey(secret.slice())).rejects.toThrow('has a password')
    expect(await typed.passkeyId()).toBeNull()
  })
  it('refuses to sign anything but a plain transaction', async () => {
    const vault = new Vault(store)
    await vault.create(newMnemonic(12), PASSWORD, {})
    await expect(vault.sign('evm', 0, '0xdeadbeef')).rejects.toThrow()
    await expect(vault.sign('evm', 0, '0x02c0')).rejects.toThrow()
    for (const v of txs.refused) await expect(vault.sign('evm', 0, v.unsigned), v.name).rejects.toThrow()
  })
  it('signs messages like the shared vectors, and never a hash as it is', async () => {
    published.allow = true
    const vault = new Vault(new Memory())
    await vault.create(accounts.vectors[0]!.mnemonic, PASSWORD, {})
    for (const v of messages.vectors) expect(await vault.signMessage(0, v.message as Hex), v.name).toBe(v.signature)
    // The bytes of a transaction give the signature of a message, which no network takes for that transaction.
    const transfer = txs.vectors[0]!
    const signature = await vault.signMessage(0, transfer.unsigned as Hex)
    expect(await recoverAddress({ hash: transfer.signingHash as Hex, signature })).not.toBe(txs.from)
    await expect(vault.signMessage(0, 'Hello' as Hex)).rejects.toThrow('Not a message')
    vault.lock()
    await expect(vault.signMessage(0, '0x00')).rejects.toThrow('locked')
  })
  it('signs calls and structured data like the shared vectors, and nothing through the wrong door', async () => {
    published.allow = true
    const vault = new Vault(new Memory())
    await vault.create(accounts.vectors[0]!.mnemonic, PASSWORD, {})
    for (const v of calls.vectors) {
      expect(await vault.signCall(0, v.unsigned as Hex), v.name).toBe(v.signed)
      await expect(vault.sign('evm', 0, v.unsigned), v.name).rejects.toThrow()
    }
    for (const v of [...calls.refused, ...txs.vectors]) await expect(vault.signCall(0, v.unsigned as Hex), v.name).rejects.toThrow()
    for (const v of typed.vectors) expect(await vault.signTypedData(0, v.text), v.name).toBe(v.signature)
    for (const v of typed.refused) await expect(vault.signTypedData(0, v.text), v.name).rejects.toThrow()
    vault.lock()
    await expect(vault.signCall(0, calls.vectors[0]!.unsigned as Hex)).rejects.toThrow('locked')
    await expect(vault.signTypedData(0, typed.vectors[0]!.text)).rejects.toThrow('locked')
  })
})
