import { beforeEach, describe, expect, it, vi } from 'vitest'
import { newMnemonic } from '../src/lib/vault/entropy'
import type { VaultRecord } from '../src/lib/vault/seal'
import { Vault, VaultLocked, type VaultStore, WrongPassword } from '../src/lib/vault/vault'
import txs from '../../shared/test-vectors/transactions.json'
import tronVectors from '../../shared/test-vectors/tron.json'
import accounts from '../../shared/test-vectors/accounts.json'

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
    const raw = JSON.stringify(store.record)
    for (const word of [...phrase.split(' ').filter((w) => w.length > 5), 'rahasia-state', PASSWORD, vault.addresses(1)[0]!]) expect(raw).not.toContain(word)
    expect(store.record!.kdf).toMatchObject({ name: 'argon2id', memory: 65536, iterations: 3 })
  })
  it('uses a fresh nonce for every write and a fresh salt for every password', async () => {
    const vault = new Vault(store)
    await vault.create(newMnemonic(12), PASSWORD, 0)
    const nonces = new Set([store.record!.secret.nonce, store.record!.state.nonce])
    for (let i = 1; i <= 20; i++) { await vault.saveState(i); nonces.add(store.record!.state.nonce) }
    expect(nonces.size).toBe(22)
    const salt = store.record!.kdf.salt
    await vault.changePassword(PASSWORD, 'password baru yang panjang')
    expect(store.record!.kdf.salt).not.toBe(salt)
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
    const good = structuredClone(store.record!)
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
  it('refuses to sign anything but a plain transaction', async () => {
    const vault = new Vault(store)
    await vault.create(newMnemonic(12), PASSWORD, {})
    await expect(vault.sign('evm', 0, '0xdeadbeef')).rejects.toThrow()
    await expect(vault.sign('evm', 0, '0x02c0')).rejects.toThrow()
  })
})
