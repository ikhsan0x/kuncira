// Chooses which coins to spend. All numbers are whole: a rate is in thousandths of a satoshi for each virtual byte.
import type { Coin } from './coin'

export type Selection<T> = { inputs: T[]; amount: bigint; fee: bigint; change: bigint }

/** Weights in quarters of a virtual byte. An input has the largest signature that can occur. */
const [FRAME, INPUT, OUTPUT] = [42n, 272n, 36n]
const CHANGE_SCRIPT = 22n
export const MAX_INPUTS = 100

const feeFor = (inputs: number, scripts: bigint[], rate: bigint) => {
  const weight = FRAME + INPUT * BigInt(inputs) + scripts.reduce((n, size) => n + OUTPUT + size * 4n, 0n)
  return (weight * rate + 3999n) / 4000n
}
/** The least that an address can be sent. Coins of the newer kinds, whose scripts have 22 or 34 bytes, take less room to spend. */
export const dustOf = (coin: Coin, script: Uint8Array): bigint => BigInt(9 + script.length + ([22, 34].includes(script.length) ? 67 : 148)) * coin.dust

/** Null when the coins do not cover the amount and the fee. */
export function select<T extends { value: bigint }>({ smallest }: Pick<Coin, 'smallest'>, coins: T[], target: bigint | 'all', script: Uint8Array, rate: bigint): Selection<T> | null {
  const cost = (INPUT * rate) / 4000n
  const useful = coins.filter((c) => c.value >= smallest && c.value > cost).sort((a, b) => (a.value > b.value ? -1 : a.value < b.value ? 1 : 0)).slice(0, MAX_INPUTS)
  const size = BigInt(script.length)
  const sum = (list: T[]) => list.reduce((n, c) => n + c.value, 0n)
  if (target === 'all') {
    const [total, fee] = [sum(useful), feeFor(useful.length, [size], rate)]
    return useful.length && total > fee ? { inputs: useful, amount: total - fee, fee, change: 0n } : null
  }
  // One coin that is just large enough tells others the least. Otherwise take the largest ones first.
  const single = useful.filter((c) => c.value >= target + feeFor(1, [size], rate)).at(-1)
  let inputs = single ? [single] : []
  for (const coin of single ? [] : useful) {
    inputs = [...inputs, coin]
    if (sum(inputs) >= target + feeFor(inputs.length, [size], rate)) break
  }
  const total = sum(inputs)
  if (!inputs.length || total < target + feeFor(inputs.length, [size], rate)) return null
  const fee = feeFor(inputs.length, [size, CHANGE_SCRIPT], rate)
  const change = total - target - fee
  // Change that is not worth spending later is left to the miners.
  return change >= smallest && change > cost ? { inputs, amount: target, fee, change } : { inputs, amount: target, fee: total - target, change: 0n }
}
