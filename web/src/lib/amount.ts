// Amounts are integers in base units. Text is parsed strictly and never rounded.
export function parseAmount(text: string, decimals: number): bigint | null {
  if (!/^(\d+\.?\d*|\.\d+)$/.test(text)) return null
  const [whole = '', part = ''] = text.split('.')
  if (part.length > decimals) return null
  return BigInt((whole || '0') + part.padEnd(decimals, '0'))
}

export function formatUnits(value: bigint, decimals: number): string {
  const digits = value.toString().padStart(decimals + 1, '0')
  const whole = digits.slice(0, digits.length - decimals)
  const part = digits.slice(digits.length - decimals).replace(/0+$/, '')
  return part ? `${whole}.${part}` : whole
}

export type Separators = { group: string; decimal: string }
const group = (whole: string, s: Separators) => whole.replace(/\B(?=(\d{3})+(?!\d))/g, s.group)

/** For display. Extra digits are cut, not rounded up, so a balance never looks larger than it is. */
export function showAmount(value: bigint, decimals: number, s: Separators, maxDigits = 6): string {
  const [whole = '0', part = ''] = formatUnits(value, decimals).split('.')
  if (value > 0n && whole === '0' && !/[1-9]/.test(part.slice(0, maxDigits))) return `<${s.decimal === ',' ? '0,' : '0.'}${'0'.repeat(maxDigits - 1)}1`
  const shown = part.slice(0, maxDigits).replace(/0+$/, '')
  return group(whole, s) + (shown ? s.decimal + shown : '')
}
/** Every digit, for the confirmation screen. */
export function showExact(value: bigint, decimals: number, s: Separators): string {
  const [whole = '0', part = ''] = formatUnits(value, decimals).split('.')
  return group(whole, s) + (part ? s.decimal + part : '')
}
export function showCents(cents: bigint, s: Separators): string {
  return `${group((cents / 100n).toString(), s)}${s.decimal}${(cents % 100n).toString().padStart(2, '0')}`
}
/** Value in US cents, from a Chainlink price with 8 decimals. */
export const toCents = (value: bigint, decimals: number, price: bigint) => (value * price) / 10n ** BigInt(decimals + 6)
