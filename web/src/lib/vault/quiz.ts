import { secureRandom } from './entropy'

export type Question = { position: number; word: string; options: string[] }

/** A fair pick below `limit`, from the secure generator like everything else. */
function pick(limit: number): number {
  for (;;) {
    const byte = secureRandom(16)[0]!
    if (byte < 256 - (256 % limit)) return byte % limit
  }
}
function shuffle<T>(items: T[]): T[] {
  const list = [...items]
  for (let i = list.length - 1; i > 0; i--) { const j = pick(i + 1); [list[i], list[j]] = [list[j]!, list[i]!] }
  return list
}
/** Asks for three words, in order, with wrong options taken from the same phrase. */
export function makeQuiz(words: string[]): Question[] {
  const positions = shuffle(words.map((_, i) => i)).slice(0, 3).sort((a, b) => a - b)
  return positions.map((i) => {
    const word = words[i]!
    const others = shuffle([...new Set(words)].filter((w) => w !== word)).slice(0, 3)
    return { position: i + 1, word, options: shuffle([word, ...others]) }
  })
}
