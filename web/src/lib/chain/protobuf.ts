// The part of Protocol Buffers that TRON transactions use: whole numbers and byte strings, in the order of their field numbers.
export type Field = [number: number, value: bigint | Uint8Array]

export const join = (parts: Uint8Array[]): Uint8Array => {
  const all = new Uint8Array(parts.reduce((n, p) => n + p.length, 0))
  let at = 0
  for (const p of parts) { all.set(p, at); at += p.length }
  return all
}
function varint(value: bigint): Uint8Array {
  if (value < 0n || value >= 1n << 63n) throw new Error('Number out of range')
  const out: number[] = []
  do { out.push(Number(value & 127n) | (value > 127n ? 128 : 0)); value >>= 7n } while (value)
  return Uint8Array.from(out)
}
/** Zeros and empty byte strings are left out, as the standard asks. */
export const encodeFields = (fields: Field[]): Uint8Array => join(fields.flatMap(([number, value]) => {
  if (typeof value === 'bigint') return value ? [varint(BigInt(number << 3)), varint(value)] : []
  return value.length ? [varint(BigInt((number << 3) | 2)), varint(BigInt(value.length)), value] : []
}))
export function decodeFields(data: Uint8Array): Map<number, bigint | Uint8Array> {
  const fields = new Map<number, bigint | Uint8Array>()
  let at = 0
  const number = () => {
    let value = 0n
    for (let shift = 0n; shift < 63n; shift += 7n) {
      const byte = data[at++]
      if (byte === undefined) throw new Error('Truncated')
      value |= BigInt(byte & 127) << shift
      if (byte < 128) return value
    }
    throw new Error('Number out of range')
  }
  while (at < data.length) {
    const tag = Number(number())
    if (fields.has(tag >> 3)) throw new Error('Repeated field')
    if ((tag & 7) === 0) fields.set(tag >> 3, number())
    else if ((tag & 7) === 2) {
      const size = Number(number())
      if (at + size > data.length) throw new Error('Truncated')
      fields.set(tag >> 3, data.slice(at, (at += size)))
    } else throw new Error('Unsupported field')
  }
  return fields
}
export const bytesOf = (fields: Map<number, bigint | Uint8Array>, number: number): Uint8Array => { const v = fields.get(number); if (v instanceof Uint8Array) return v; throw new Error('Missing field') }
export const numberOf = (fields: Map<number, bigint | Uint8Array>, number: number): bigint => { const v = fields.get(number) ?? 0n; if (typeof v === 'bigint') return v; throw new Error('Unexpected field') }
