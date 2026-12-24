// Structured data that an app asks to sign (EIP-712, "eth_signTypedData_v4"). It is read strictly and written again with only the
// parts that count for the signature. The screen shows that, and the vault signs nothing that would read differently.
import { type Address, getAddress, isAddress } from 'viem'

export type Field = { name: string; type: string }
type Values = { [name: string]: unknown }
export type TypedData = { types: Record<string, Field[]>; primaryType: string; domain: Values; message: Values }
export type ReadTypedData = {
  data: TypedData
  /** The same in one fixed form, with every number as a text. */
  text: string
  /** The network and the contract that the signature is for, where the data names them. */
  chainId?: bigint; contract?: Address
}

const DOMAIN: Record<string, string> = { name: 'string', version: 'string', chainId: 'uint256', verifyingContract: 'address', salt: 'bytes32' }
const NAME = /^(?!__proto__$)[A-Za-z_$][\w$]*$/
const WHOLE = /^(u?int)(8|16|24|32|40|48|56|64|72|80|88|96|104|112|120|128|136|144|152|160|168|176|184|192|200|208|216|224|232|240|248|256)$/
const BYTES = /^bytes([1-9]|[12]\d|3[0-2])?$/
const plain = (type: string) => type === 'string' || type === 'bool' || type === 'address' || WHOLE.test(type) || BYTES.test(type)
const base = (type: string) => type.replace(/(\[\d*\])*$/, '')
const isObject = (v: unknown): v is Values => typeof v === 'object' && v !== null && !Array.isArray(v)
const MOST_TEXT = 100_000
const MOST_PARTS = 2000
const MOST_DEPTH = 12
function check(right: unknown, why: string): asserts right { if (!right) throw new Error(why) }

/** Throws on everything that wallets and contracts could understand in different ways. */
export function readTypedData(given: string): ReadTypedData {
  check(given.length <= MOST_TEXT, 'The data is too long')
  const raw: unknown = JSON.parse(given)
  check(isObject(raw) && isObject(raw.types) && isObject(raw.domain) && isObject(raw.message) && typeof raw.primaryType === 'string', 'A part of the data is missing')
  const { types: all, primaryType, domain, message } = raw as { types: Values; primaryType: string; domain: Values; message: Values }
  check(primaryType !== 'EIP712Domain', 'The data has no message')

  const types: Record<string, Field[]> = Object.create(null)
  const read = (name: string): Field[] => {
    const list = Object.hasOwn(all, name) ? all[name] : undefined
    check(NAME.test(name) && !plain(name) && Array.isArray(list) && list.length, `The type ${name} is missing`)
    const fields = list.map((f: unknown): Field => { check(isObject(f) && typeof f.name === 'string' && NAME.test(f.name) && typeof f.type === 'string', `A field of ${name} is broken`); return { name: f.name, type: f.type } })
    check(new Set(fields.map((f) => f.name)).size === fields.length, `Two fields of ${name} have one name`)
    return fields
  }
  /** Only the types that the message uses. */
  const collect = (name: string) => {
    if (name in types) return
    types[name] = read(name)
    for (const { type } of types[name]) if (!plain(base(type))) collect(base(type))
  }
  collect(primaryType)
  check(!('EIP712Domain' in types), 'The domain is no part of a message')
  types.EIP712Domain = Object.hasOwn(all, 'EIP712Domain') ? read('EIP712Domain') : Object.keys(DOMAIN).filter((name) => Object.hasOwn(domain, name)).map((name) => ({ name, type: DOMAIN[name]! }))
  check(types.EIP712Domain.length && types.EIP712Domain.every((f) => Object.hasOwn(DOMAIN, f.name) && DOMAIN[f.name] === f.type), 'The domain is not like others')

  let parts = 0
  const value = (type: string, v: unknown, depth: number): unknown => {
    check(++parts <= MOST_PARTS && depth <= MOST_DEPTH, 'The data has too many parts')
    const list = /^(.*)\[(\d*)\]$/.exec(type)
    if (list) {
      check(Array.isArray(v) && (!list[2] || v.length === Number(list[2])), `Expected ${type}`)
      return v.map((item) => value(list[1]!, item, depth + 1))
    }
    if (type in types) return struct(type, v, depth + 1)
    // Half a character would be signed as another one than the screen shows.
    if (type === 'string') { check(typeof v === 'string' && !/\p{Surrogate}/u.test(v), 'Expected a text'); return v }
    if (type === 'bool') { check(typeof v === 'boolean', 'Expected true or false'); return v }
    if (type === 'address') { check(typeof v === 'string' && isAddress(v, { strict: false }), 'Expected an address'); return getAddress(v.toLowerCase()) }
    const [, sign, bits] = WHOLE.exec(type) ?? []
    if (sign) {
      check(typeof v === 'number' ? Number.isSafeInteger(v) : typeof v === 'string' && /^(-?\d{1,78}|0x[\da-f]{1,64})$/i.test(v), 'Expected a whole number')
      const [n, size] = [BigInt(v as string | number), BigInt(bits!)]
      check(sign === 'uint' ? n >= 0n && n < 1n << size : n >= -(1n << (size - 1n)) && n < 1n << (size - 1n), `The number does not fit into ${type}`)
      return n
    }
    const length = BYTES.exec(type)?.[1]
    check(BYTES.test(type) && typeof v === 'string' && /^0x([\da-f]{2})*$/i.test(v) && (!length || v.length === 2 + 2 * Number(length)), `Expected ${type}`)
    return v.toLowerCase()
  }
  const struct = (name: string, v: unknown, depth: number): Values => {
    check(isObject(v), `Expected ${name}`)
    return Object.fromEntries(types[name]!.map((f) => { check(Object.hasOwn(v, f.name), `${name} has no ${f.name}`); return [f.name, value(f.type, v[f.name], depth)] }))
  }
  const data: TypedData = { types: { ...types }, primaryType, domain: struct('EIP712Domain', domain, 0), message: struct(primaryType, message, 0) }
  const { chainId, verifyingContract } = data.domain as { chainId?: bigint; verifyingContract?: Address }
  return { data, text: write(data), ...(chainId !== undefined && { chainId }), ...(verifyingContract && { contract: verifyingContract }) }
}
const write = (data: TypedData) => JSON.stringify(data, (_, v: unknown) => (typeof v === 'bigint' ? v.toString() : v))

/** The definition of a type as contracts write it, with the types it uses. Two that are equal here mean the same to a contract. */
export function definition({ types }: TypedData, name: string): string {
  const used = new Set<string>()
  const add = (n: string) => { if (used.has(n)) return; used.add(n); for (const { type } of types[n]!) if (types[base(type)]) add(base(type)) }
  add(name)
  used.delete(name)
  return [name, ...[...used].sort()].map((n) => `${n}(${types[n]!.map((f) => `${f.type} ${f.name}`).join(',')})`).join('')
}

/** Everything that is signed, one value on each line. Texts are in quotes, so that none can look like another line. */
export function listTypedData({ types, primaryType, domain, message }: TypedData): string {
  const lines: string[] = []
  const add = (label: string, type: string, v: unknown, depth: number) => {
    const start = `${'  '.repeat(depth)}${label}:`
    const item = type.replace(/\[\d*\]$/, '')
    if (Array.isArray(v)) { lines.push(v.length ? start : `${start} []`); v.forEach((x, i) => add(String(i + 1), item, x, depth + 1)) }
    else if (types[type]) { lines.push(start); for (const f of types[type]) add(f.name, f.type, (v as Values)[f.name], depth + 1) }
    else lines.push(`${start} ${type === 'string' ? JSON.stringify(v) : String(v)}`)
  }
  add(primaryType, primaryType, message, 0)
  add('EIP712Domain', 'EIP712Domain', domain, 0)
  return lines.join('\n')
}
/** The form that viem hashes. */
export const forSigning = ({ data }: ReadTypedData) => data as { types: Record<string, Field[]>; primaryType: string; domain: Record<string, never>; message: Values }
