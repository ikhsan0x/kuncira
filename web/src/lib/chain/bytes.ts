export const join = (parts: Uint8Array[]): Uint8Array => {
  const all = new Uint8Array(parts.reduce((n, p) => n + p.length, 0))
  let at = 0
  for (const p of parts) { all.set(p, at); at += p.length }
  return all
}
export const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i])
export const littleEndian = (value: bigint, size: number): Uint8Array => {
  if (value < 0n || value >= 1n << BigInt(size * 8)) throw new Error('Number out of range')
  return Uint8Array.from({ length: size }, (_, i) => Number((value >> BigInt(i * 8)) & 255n))
}
export const fromLittleEndian = (bytes: Uint8Array): bigint => bytes.reduceRight((n, b) => (n << 8n) | BigInt(b), 0n)
