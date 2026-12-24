/// <reference lib="webworker" />
import { type IDBPDatabase, openDB } from 'idb'
import type { Hex } from 'viem'
import type { Family } from '../chain/networks'
import type { WordCount } from './entropy'
import type { PasskeySecret } from './passkey-keys'
import type { VaultRecord } from './seal'
import { Vault, type VaultStore } from './vault'

declare const self: DedicatedWorkerGlobalScope
let database: Promise<IDBPDatabase> | undefined
const db = () => (database ??= openDB('kuncira', 1, { upgrade: (d) => void d.createObjectStore('vault') }))
const store: VaultStore = {
  read: async () => (await db()).get('vault', 'record') as Promise<VaultRecord | undefined>,
  write: async (record) => void (await (await db()).put('vault', record, 'record')),
  clear: async () => (await db()).clear('vault'),
}
const vault = new Vault(store, () => self.postMessage({ event: 'locked' }))

const api = {
  exists: () => vault.exists(),
  passkeyId: () => vault.passkeyId(),
  newPhrase: (words: WordCount) => vault.newPhrase(words),
  create: (phrase: string, password: string, state: unknown) => vault.create(phrase, password, state),
  unlock: (password: string) => vault.unlock(password),
  reveal: (password: string) => vault.reveal(password),
  createFromPasskey: (id: string, passkey: PasskeySecret, state: unknown) => vault.createFromPasskey(id, passkey, state),
  unlockWithPasskey: (secret: Uint8Array<ArrayBuffer>) => vault.unlockWithPasskey(secret),
  revealWithPasskey: (secret: Uint8Array<ArrayBuffer>) => vault.revealWithPasskey(secret),
  changePassword: (current: string, next: string) => vault.changePassword(current, next),
  saveState: (state: unknown) => vault.saveState(state),
  addresses: (count: number) => vault.addresses(count),
  sign: (family: Family, account: number, unsigned: string) => vault.sign(family, account, unsigned),
  signMessage: (account: number, message: Hex) => vault.signMessage(account, message),
  signCall: (account: number, unsigned: Hex) => vault.signCall(account, unsigned),
  signTypedData: (account: number, text: string) => vault.signTypedData(account, text),
  setIdle: (minutes: number) => vault.setIdle(minutes),
  touch: () => vault.touch(),
  lock: () => vault.lock(),
  erase: () => vault.erase(),
}
export type VaultApi = typeof api

self.onmessage = async ({ data }: MessageEvent<{ id: number; method: keyof VaultApi; args: unknown[] }>) => {
  const { id, method, args } = data
  try {
    if (!Object.hasOwn(api, method)) throw new Error('Unknown request')
    self.postMessage({ id, value: await (api[method] as (...a: unknown[]) => unknown)(...args) })
  } catch (e) {
    const { name, message } = e instanceof Error ? e : new Error('Unknown error')
    self.postMessage({ id, error: { name, message } })
  }
}
