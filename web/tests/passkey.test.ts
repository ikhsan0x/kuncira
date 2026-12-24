import { hexToBytes } from '@noble/hashes/utils.js'
import { describe, expect, it } from 'vitest'
import { PRF_INPUT, passkeyPhrase, passkeyVaultKey, readBackup } from '../src/lib/vault/passkey-keys'
import { checkPhrase } from '../src/lib/vault/phrase'
import file from '../../shared/test-vectors/passkey.json'

const bytes = (hex: string) => hexToBytes(hex.slice(2)) as Uint8Array<ArrayBuffer>
const of = (v: { secret: string; handle: string }) => ({ secret: bytes(v.secret), handle: bytes(v.handle) })

describe('a wallet from a passkey', () => {
  it('is the same as in the Android app', () => {
    expect(PRF_INPUT).toBe(file.prfInput)
    expect(file.vectors.length).toBeGreaterThan(2)
    for (const v of file.vectors) {
      expect(passkeyPhrase(of(v))).toBe(v.mnemonic)
      expect(passkeyVaultKey(of(v))).toEqual(bytes(v.vaultKey))
      expect(checkPhrase(v.mnemonic).problem).toBe('public')
    }
  })

  it('needs a full secret and a full handle', () => {
    const { secret, handle } = of(file.vectors[0]!)
    for (const bad of [new Uint8Array(0), new Uint8Array(32), new Uint8Array(32).fill(7), secret.slice(0, 31)]) expect(() => passkeyPhrase({ secret: bad, handle })).toThrow('no-secret')
    for (const bad of [new Uint8Array(0), new Uint8Array(64), handle.slice(0, 63)]) expect(() => passkeyPhrase({ secret, handle: bad })).toThrow('broken')
  })

  it('knows where the passkey is kept', () => {
    for (const v of file.authenticatorData) {
      if (v.backup) expect(readBackup(bytes(v.data), file.site)).toBe(v.backup)
      else expect(() => readBackup(bytes(v.data), file.site), v.why).toThrow('broken')
    }
  })
})
