// The key drawing described in docs/account-key.md.
import { keccak256, stringToHex } from 'viem'

/** The digits of an EVM address, or of the hash of any other address. */
const digits = (address: string) => [...(address.startsWith('0x') ? address : keccak256(stringToHex(address))).slice(2).toLowerCase()].map((c) => Number.parseInt(c, 16))
export const depthsOf = (address: string, count = 7) => digits(address).slice(0, count).map((d) => d % 5)

export function keyBlade(address: string): string {
  const base = 27
  const cuts = depthsOf(address).map((depth, i) => {
    const x = 45 + i * 10
    const y = base - depth * 2.7
    return `L${(x + 4.4).toFixed(1)} ${base}L${(x + 2.4).toFixed(1)} ${y.toFixed(1)}L${(x - 2.4).toFixed(1)} ${y.toFixed(1)}L${(x - 4.4).toFixed(1)} ${base}`
  })
  return `M30 10H109L117 17.5L112 ${base}${cuts.reverse().join('')}H36V31H30Z`
}

export const EDGE = { unit: 56, height: 18 }
export function bandEdge(address: string, units: number): string {
  const { unit, height } = EDGE
  const all = digits(address)
  let d = `M0 0V${height}`
  for (let i = 0; i < units; i++) {
    const cut = ((all[i % all.length] ?? 0) % 5) * 3.5
    const x = i * unit + unit * 0.16
    const w = unit * 0.68
    if (cut) d += `L${x.toFixed(1)} ${height}l${cut} ${-cut}H${(x + w - cut).toFixed(1)}l${cut} ${cut}`
  }
  return `${d}H${units * unit}V0Z`
}
