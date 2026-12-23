import decodeQR from 'qr/decode.js'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { tron } from '../src/lib/chain/tron'
import { depthsOf } from '../src/lib/account-key'
import { addressGroups } from '../src/lib/chain'
import { addressFromScan, checkAddress } from '../src/lib/chain/evm/address'
import { formatUnits, parseAmount, showAmount, showCents, showExact, toCents } from '../src/lib/amount'
import { EntropyError, newMnemonic, secureRandom } from '../src/lib/vault/entropy'
import { checkPhrase } from '../src/lib/vault/phrase'
import { qrRows } from '../src/lib/ui/qr'
import accountKey from '../../shared/test-vectors/account-key.json'
import addresses from '../../shared/test-vectors/addresses.json'
import amounts from '../../shared/test-vectors/amounts.json'
import bip39 from '../../shared/test-vectors/bip39.json'

const id = { group: '.', decimal: ',' }

describe('entropy', () => {
  afterEach(() => vi.unstubAllGlobals())
  const stub = (fill: (b: Uint8Array, call: number) => void) => {
    let call = 0
    vi.stubGlobal('crypto', { getRandomValues: (b: Uint8Array) => { fill(b, call++); return b } })
  }
  it('makes valid, different phrases of both lengths', () => {
    const seen = new Set<string>()
    for (let i = 0; i < 200; i++) for (const words of [12, 24] as const) {
      const phrase = newMnemonic(words)
      expect(checkPhrase(phrase)).toEqual({ phrase, words })
      seen.add(phrase)
    }
    expect(seen.size).toBe(400)
  })
  it('uses every bit of the generator', () => {
    const seen = new Uint8Array(32)
    for (let i = 0; i < 64; i++) secureRandom(32).forEach((b, j) => { seen[j]! |= b })
    expect(seen.every((b) => b === 255)).toBe(true)
  })
  it('stops when the generator is missing', () => { vi.stubGlobal('crypto', undefined); expect(() => newMnemonic(12)).toThrow(EntropyError) })
  it('stops when the generator returns zeros', () => { stub(() => {}); expect(() => newMnemonic(12)).toThrow(EntropyError) })
  it('stops when the generator repeats itself', () => { stub((b) => b.fill(7)); expect(() => newMnemonic(24)).toThrow(EntropyError) })
  it('stops when the generator throws', () => { stub(() => { throw new Error('no entropy') }); expect(() => newMnemonic(12)).toThrow('no entropy') })
  it('never offers fewer than 128 bits', () => { expect(() => newMnemonic(9 as 12)).toThrow(EntropyError) })
})

describe('shared vectors', () => {
  it('addresses', () => {
    for (const v of addresses.accept) expect(checkAddress(v.input).address).toBe(v.address)
    for (const v of addresses.reject) expect(checkAddress(v.input).problem, v.input).toBeDefined()
  })
  it('amounts', () => {
    for (const v of amounts.accept) expect(parseAmount(v.input, v.decimals)).toBe(BigInt(v.units))
    for (const v of amounts.reject) expect(parseAmount(v.input, v.decimals), v.input).toBeNull()
  })
  it('account key', () => { for (const v of accountKey.vectors) expect(depthsOf(v.address)).toEqual(v.depths) })
  it('phrases', () => {
    for (const v of bip39.invalid) expect(checkPhrase(v.mnemonic).problem, v.mnemonic).toBeDefined()
    for (const v of bip39.vectors) expect(checkPhrase(v.mnemonic).problem).toBe('public')
  })
})

it('reads addresses from QR codes', () => {
  const a = '0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed'
  for (const text of [a, ` ${a}\n`, `ethereum:${a}`, `ethereum:${a}@8453?value=1e18`, `ethereum:pay-${a}/transfer`]) expect(addressFromScan(text).address).toBe(a)
  expect(addressFromScan('bitcoin:bc1qxyz').problem).toBe('prefix')
  expect(addressGroups(a)).toHaveLength(10)
  expect(addressGroups(a).join('')).toBe(a)
})

it('formats amounts without rounding up', () => {
  expect(showAmount(642000000000000000n, 18, id)).toBe('0,642')
  expect(showAmount(1999999999999999999n, 18, id)).toBe('1,999999')
  expect(showAmount(1n, 18, id)).toBe('<0,000001')
  expect(showAmount(1234567000000n, 6, id)).toBe('1.234.567')
  expect(showExact(50000000000000001n, 18, id)).toBe('0,050000000000000001')
  expect(formatUnits(parseAmount('412.5', 6)!, 6)).toBe('412.5')
  expect(showCents(toCents(642000000000000000n, 18, 315000000000n), id)).toBe('2.022,30')
  expect(showCents(5n, id)).toBe('0,05')
})

it('draws a QR code that reads back as the same address', () => {
  for (const { address } of accountKey.vectors) {
    const rows = qrRows(address)
    const [scale, margin] = [6, 4]
    const width = (rows.length + margin * 2) * scale
    const data = new Uint8ClampedArray(width * width * 4).fill(255)
    rows.forEach((row, y) => row.forEach((on, x) => {
      if (on) for (let dy = 0; dy < scale; dy++) for (let dx = 0; dx < scale; dx++) data.fill(0, (((y + margin) * scale + dy) * width + (x + margin) * scale + dx) * 4, (((y + margin) * scale + dy) * width + (x + margin) * scale + dx) * 4 + 3)
    }))
    const text = decodeQR({ width, height: width, data })
    expect((address.startsWith('0x') ? addressFromScan(text) : tron.fromScan(text)).address).toBe(address)
  }
})
