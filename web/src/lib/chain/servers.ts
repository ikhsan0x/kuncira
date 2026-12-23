// Asks a network's servers over plain HTTP. When one does not answer, the next one is asked.
export type Json = Record<string, unknown>
export type Ask = (path: string, body?: unknown) => Promise<Json>

export class Servers {
  readonly #urls: string[]
  readonly #check: (ask: Ask) => Promise<void>
  readonly #fault: (answer: Json) => unknown
  readonly #checked = new Map<string, Promise<void>>()

  /** `check` throws unless the server is on the right network. `fault` finds an error that a server put into a normal answer. */
  constructor(urls: string[], check: (ask: Ask) => Promise<void>, fault: (answer: Json) => unknown = () => undefined) {
    this.#urls = urls
    this.#check = check
    this.#fault = fault
  }

  async #one(url: string, path: string, body?: unknown): Promise<Json> {
    const init: RequestInit = body === undefined ? {} : { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }
    const res = await fetch(url.replace(/\/+$/, '') + path, { ...init, signal: AbortSignal.timeout(12_000), referrerPolicy: 'no-referrer', credentials: 'omit' })
    if (!res.ok) throw new Error(`HTTP ${res.status}`) // a limit can look like an empty account, so never read such an answer
    const answer = (await res.json()) as Json
    const fault = this.#fault(answer)
    if (fault !== undefined) throw new Error(String(fault).slice(0, 160))
    return answer
  }

  #ready(url: string): Promise<void> {
    let done = this.#checked.get(url)
    if (!done) {
      done = this.#check((path, body) => this.#one(url, path, body))
      this.#checked.set(url, done)
      done.catch(() => this.#checked.delete(url))
    }
    return done
  }

  /** Succeeds when at least one server is on the right network. */
  ready = () => this.#any((url) => this.#ready(url))
  ask: Ask = (path, body) => this.#any(async (url) => { await this.#ready(url); return this.#one(url, path, body) })

  async #any<T>(use: (url: string) => Promise<T>): Promise<T> {
    let last: unknown = new Error('No server')
    for (const url of this.#urls) try { return await use(url) } catch (e) { last = e }
    throw last
  }
}

const cache = new Map<string, Servers>()
/** Keeps one `Servers` for each network, so that each server is checked once. */
export function serversFor(id: string, urls: string[], make: () => Servers): Servers {
  const key = `${id} ${urls.join(' ')}`
  const known = cache.get(key) ?? make()
  cache.set(key, known)
  return known
}

/** A whole number from an answer. Missing means zero, because servers leave zeros out. */
export function whole(value: unknown): bigint {
  if (value === undefined || value === null) return 0n
  if (typeof value === 'number' && Number.isSafeInteger(value) && value >= 0) return BigInt(value)
  if (typeof value === 'string' && /^\d{1,78}$/.test(value)) return BigInt(value)
  throw new Error('Expected a whole number')
}
