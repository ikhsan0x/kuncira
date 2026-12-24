// The connections to apps. They are open only while the wallet is: a locked one forgets their keys, and requests wait at the relay.
import { createSignInMessage, JabatError, openPairing, type Proposal, resumeWalletSession, RpcError, RpcErrorCode, type WalletRequest, type WalletSession, type WalletSessionOptions } from '@jabat/core'
import { type Hex, stringToHex } from 'viem'
import { app, type SavedApp, type SavedPermission } from '../app.svelte'
import { type Network, networkById } from '../chain/networks'
import { takingBack } from '../chain/evm/call'
import { type Ask, hostOf, nameOf, networkOf, readRequest, UNSUPPORTED } from './requests'

/** Something an app wants, until the user has decided. */
export type Request = { id: string; /** Null for what the user started in Kuncira. */ from: SavedApp | null; /** The number of the account that it is for. */ account: number; ask: Ask; /** True while the approved request is carried out. */ deciding: boolean; answer(result: string): void; refuse(error?: RpcError): void }
/** An app that wants to connect. */
export type Offer = {
  name: string; url: string; host: string | null; networks: Network[]
  /** How many of its networks Kuncira does not have, or has switched off. */
  missing: number
  /** The website that it wants the user to log in to along the way. */
  login?: string
  /** The whole text that the login signs. */
  message?: string
  /** False when that is another website, which only a dishonest app wants. */
  honest: boolean
}
export type ConnectProblem = 'link' | 'expired' | 'relay'

/** An app can wait for one answer at a time, and all together for five, so that none can flood the user. */
const MOST_WAITING = 5
export const MOST_APPS = 20
/** What an account is called between apps and wallets (CAIP-10). */
const idOf = (network: Network, owner: string) => `eip155:${network.chainId}:${owner}`
const declined = () => new RpcError(RpcErrorCode.UserRejected, 'The user declined')

class Apps {
  offer = $state.raw<Offer | null>(null)
  waiting = $state.raw<Request[]>([])
  /** The one on the screen. */
  current = $derived(this.waiting[0])
  #proposal: Proposal | null = null
  #tries = 0
  readonly #sessions = new Map<string, WalletSession>()

  /** Reads a link or code of an app, and asks the relay what the app wants. */
  async open(link: string): Promise<ConnectProblem | null> {
    await this.decline()
    if (!link.trim().startsWith('jabat:')) return 'link'
    const now = this.#tries
    try {
      const proposal = await openPairing(link.trim())
      // The user left or locked the wallet while the relay was asked.
      if (now !== this.#tries || app.status !== 'open') { void proposal.reject().catch(() => {}); return null }
      const { metadata, chains, signIn } = proposal
      const networks = chains.map(networkOf).filter((n): n is Network => !!n && app.networks.some((known) => known.id === n.id))
      const host = hostOf(metadata.url)
      let message: string | undefined
      try { if (signIn && networks[0]) message = createSignInMessage({ ...signIn, account: idOf(networks[0], app.address) }) } catch { void proposal.reject().catch(() => {}); return 'link' }
      this.#proposal = proposal
      proposal.onDisconnect(() => { if (this.#proposal === proposal) this.#forget() })
      this.offer = { name: nameOf(metadata.name), url: metadata.url, host, networks, missing: chains.length - networks.length, honest: !signIn || signIn.domain === host, ...(signIn && { login: signIn.domain }), ...(message && { message }) }
      return null
    } catch (e) {
      if (!(e instanceof JabatError)) throw e
      return e.code === 'invalid_uri' ? 'link' : ['expired', 'cancelled'].includes(e.code) ? 'expired' : 'relay'
    }
  }
  #forget() { this.#proposal = null; this.offer = null }

  async decline() {
    const proposal = this.#proposal
    this.#tries++
    this.#forget()
    await proposal?.reject().catch(() => {})
  }

  /** Shares the open account, and logs in along the way if the app asked for it. */
  async connect() {
    const [proposal, offer, account, owner] = [this.#proposal, this.offer, app.data.current, app.address]
    if (!proposal || !offer?.honest || !offer.networks.length) return
    if (app.data.apps.length >= MOST_APPS) throw new Error('Too many apps')
    const accounts = offer.networks.map((n) => idOf(n, owner))
    // Exactly the text that was on the screen.
    const signIn = offer.message ? { message: offer.message, signature: await app.signMessage(account, stringToHex(offer.message)) } : undefined
    // The connection is stored as soon as it exists, and that is before `approve` is done.
    const entry: SavedApp = { id: crypto.randomUUID(), saved: '', name: offer.name, url: offer.url, account, expires: 0 }
    let session: WalletSession
    try { session = await proposal.approve({ accounts, ...(signIn && { signIn }), ...this.#options(entry.id, entry) }) } catch (e) { await this.#remove(entry.id); throw e }
    this.#follow(entry.id, session)
    this.#find(entry.id)!.expires = session.expiresAt
    this.#forget()
    await app.save()
  }

  #find = (id: string) => app.data.apps.find((a) => a.id === id)
  #options(id: string, fresh?: SavedApp): WalletSessionOptions {
    return {
      onRequest: (request) => this.#ask(id, request),
      // The app's request is shown only after this, so that one that was answered never comes back.
      onChange: async (saved) => {
        if (app.status !== 'open') throw new Error('The wallet is locked')
        const entry = this.#find(id)
        if (entry) entry.saved = saved
        else if (fresh) app.data.apps.push({ ...fresh, saved })
        await app.save()
      },
    }
  }
  #follow(id: string, session: WalletSession) {
    this.#sessions.set(id, session)
    session.onDisconnect(() => void this.#remove(id))
  }
  async #remove(id: string) {
    this.#sessions.delete(id)
    this.waiting = this.waiting.filter((r) => r.from?.id !== id)
    if (app.status !== 'open' || !this.#find(id)) return
    app.data.apps = app.data.apps.filter((a) => a.id !== id)
    await app.save()
  }
  async disconnect(id: string) {
    const session = this.#sessions.get(id)
    await this.#remove(id)
    await session?.disconnect().catch(() => {})
  }

  #ask(id: string, request: WalletRequest): Promise<string> {
    const from = this.#find(id)
    const owner = from && app.addresses[from.account]?.evm
    if (!owner) throw new RpcError(RpcErrorCode.Unauthorized, 'This account was not shared')
    const ask = readRequest(request, owner as Hex)
    if ('network' in ask && !app.networks.some((n) => n.id === ask.network.id)) throw new RpcError(RpcErrorCode.Unauthorized, 'The user switched this network off')
    if (this.waiting.length >= MOST_WAITING || this.waiting.some((r) => r.from?.id === id)) throw new RpcError(-32005, 'Kuncira is still waiting for the user')
    return this.#show(from, from.account, ask)
  }
  #show(from: SavedApp | null, account: number, ask: Ask): Promise<string> {
    return new Promise((resolve, reject) => {
      const done = () => { this.waiting = this.waiting.filter((r) => r !== asked) }
      const asked: Request = {
        id: crypto.randomUUID(), from, account, ask, deciding: false,
        answer: (result) => { done(); resolve(result) },
        refuse: (error = ask.kind === 'unsupported' ? new RpcError(UNSUPPORTED, 'Kuncira cannot show what this request does, so it does not support it') : declined()) => { done(); reject(error) },
      }
      this.waiting = [...this.waiting, asked]
    })
  }
  /** Takes a permission back. The user checks it like anything that an app asks for. */
  async takeBack({ networkId, asset, spender, kind, id }: SavedPermission) {
    const network = networkById(networkId)
    if (!network || this.waiting.some((r) => !r.from)) return
    await this.#show(null, app.data.current, { ...takingBack(kind, asset as Hex, spender as Hex, BigInt(id ?? 0)), network }).catch(() => {})
  }

  opened() {
    for (const { id, saved } of [...app.data.apps]) {
      try { this.#follow(id, resumeWalletSession(saved, this.#options(id))) } catch { void this.#remove(id) }
    }
  }
  /** Lets go of every connection without ending it. What is on the screen counts as declined, so that the app does not wait in vain. */
  closed() {
    const sessions = [...this.#sessions.values()]
    this.#sessions.clear()
    for (const r of this.waiting) if (!r.deciding) r.refuse(declined())
    this.waiting = []
    void this.decline()
    for (const session of sessions) {
      const close = setTimeout(() => session.close(), 3000)
      void session.idle().finally(() => { clearTimeout(close); session.close() })
    }
  }
  /** Tells every app before the wallet is erased. */
  async erasing() {
    const goodbyes = Promise.all([...this.#sessions.values()].map((s) => s.disconnect().catch(() => {})))
    await Promise.race([goodbyes, new Promise((r) => setTimeout(r, 3000))])
  }
}
export const apps = new Apps()
app.connections = apps
