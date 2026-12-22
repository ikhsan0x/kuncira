export const MIN_PASSWORD = 12

export type PasswordGrade = 'short' | 'simple' | 'fair' | 'strong'
/** Length matters most. This only catches passwords that are long but obvious. */
export function judgePassword(text: string): PasswordGrade {
  const chars = [...text.toLowerCase()]
  if (chars.length < MIN_PASSWORD) return 'short'
  const steps = new Set(chars.slice(1).map((c, i) => c.codePointAt(0)! - chars[i]!.codePointAt(0)!))
  const half = text.slice(0, Math.floor(text.length / 2)).toLowerCase()
  if (new Set(chars).size < 6 || steps.size <= 2 || text.toLowerCase() === half + half || /^(password|kuncira|qwerty|sandi)[\d\W]*$/i.test(text)) return 'simple'
  return chars.length >= 16 ? 'strong' : 'fair'
}
