// Asks a network's servers over plain HTTP. When one does not answer, the next one is asked.
export type Json = Record<string, unknown>
/** The server answered, but not with a result. `body` can say why. */
export class HttpError extends Error {
  readonly status: number
  readonly body: string
  constructor(status: number, body: string) { super(`HTTP ${status}`); this.name = 'HttpError'; this.status = status; this.body = body }
}
/** One server, for conversations that must not jump between servers. */
export type Server = {
  url: string
  /** Text is sent as it is, without a header that would make browsers ask for permission first. */
  text(path: string, body?: string): Promise<string>
}
export async function askText(url: string, path: string, init: RequestInit = {}): Promise<string> {
  const res = await fetch(url.replace(/\/+$/, '') + path, { ...init, signal: AbortSignal.timeout(12_000), referrerPolicy: 'no-referrer', credentials: 'omit' })
  // A limit can look like an empty account, so an answer with an error status is never read as a result.
  if (!res.ok) throw new HttpError(res.status, (await res.text()).slice(0, 400))
  return res.text()
}
export type Ask = (path: string, body?: unknown) => Promise<Json>

export class Servers {
  readonly #urls: string[]
  readonly #check: (ask: Ask, server: Server) => Promise<void>
  readonly #fault: (answer: Json) => unknown
  readonly #checked = new Map<string, Promise<void>>()

  /** `check` throws unless the server is on the right network. `fault` finds an error that a server put into a normal answer. */
  constructor(urls: string[], check: (ask: Ask, server: Server) => Promise<void>, fault: (answer: Json) => unknown = () => undefined) {
    this.#urls = urls
    this.#check = check
    this.#fault = fault
  }

  async #one(url: string, path: string, body?: unknown): Promise<Json> {
    const init: RequestInit = body === undefined ? {} : { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }
    const answer = JSON.parse(await this.#text(url, path, init)) as Json
    const fault = this.#fault(answer)
    if (fault !== undefined) throw new Error(String(fault).slice(0, 160))
    return answer
  }
  #text = askText

  #ready(url: string): Promise<void> {
    let done = this.#checked.get(url)
    if (!done) {
      done = this.#check((path, body) => this.#one(url, path, body), this.#server(url))
      this.#checked.set(url, done)
      done.catch(() => this.#checked.delete(url))
    }
    return done
  }

  /** Succeeds when at least one server is on the right network. */
  ready = () => this.#any((url) => this.#ready(url))
  ask: Ask = (path, body) => this.#any(async (url) => { await this.#ready(url); return this.#one(url, path, body) })

  #server = (url: string): Server => ({ url, text: (path, body) => this.#text(url, path, body === undefined ? {} : { method: 'POST', body }) })
  /** Holds a whole conversation with one server, and starts again with the next one when it fails. */
  talk = <T>(use: (server: Server) => Promise<T>) => this.#any(async (url) => { await this.#ready(url); return use(this.#server(url)) })
  /** Asks every server the same, and gives what each one said. */
  askEach = (path: string, body?: unknown) => Promise.all(this.#urls.map(async (url) => { try { await this.#ready(url); return await this.#one(url, path, body) } catch (e) { return e as Error } }))
  /** Does the same with every server, and gives what each one said. */
  every = <T>(use: (server: Server) => Promise<T>) => Promise.all(this.#urls.map(async (url) => { try { await this.#ready(url); return await use(this.#server(url)) } catch (e) { return e as Error } }))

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
