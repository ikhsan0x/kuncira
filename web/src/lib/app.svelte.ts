// The state of the open wallet. Everything in `data` is stored encrypted by the vault worker.
import { type Hex, recoverMessageAddress, recoverTypedDataAddress } from 'viem'
import { showAmount, showCents, toCents } from './amount'
import { forgetAccounts, KINDS, kindOf, openChain, readBalances, shortAddress } from './chain'
import { fetchHistory, mergeHistory } from './chain/etherscan'
import { forSigning, readTypedData } from './chain/evm/typed-data'
import { type AssetId, type Family, type Network, networkById, NETWORKS, type Token } from './chain/networks'
import { type Address, type HistoryItem, type HistoryPage, type HistoryProblem, type Holding, type Owner, type PermitKind, type Prepared, type PreparedCall, Refused, TransferError } from './chain/types'
import { type OpenPasskey, readPasskey } from './passkey'
import { settings, t } from './settings.svelte'
import { openVault } from './vault/client'
import type { AccountAddresses } from './vault/signers'

/** A connected app. `saved` holds the keys of the connection, so it is kept like everything else here: encrypted. */
export type SavedApp = { id: string; saved: string; name: string; url: string; account: number; expires: number }
/** A permission that was given through Kuncira, kept to find it again and take it back. What it allows now is read from the network. */
export type SavedPermission = { networkId: string; owner: Owner; kind: PermitKind; asset: AssetId; spender: Address; id?: string; symbol: string; decimals: number | null; app: string; time: number
  /** For one that was only signed: until when somebody can still hand it in, in seconds. */
  usable?: number
}
export type WalletData = { version: 1; accounts: { name: string }[]; current: number; tokens: { networkId: string; token: Token }[]; sent: Record<string, HistoryItem[]>; rpc: Record<string, string>; etherscanKey: string; testnets: boolean; hidden: string[]
  /** Transfers seen on networks whose servers forget them, by address. */
  seen: Record<string, HistoryItem[]>
  /** The number of the first unused address, for accounts whose address changes. */
  next: Record<string, number>
  /** The user has written the seed phrase down and was tested on it. Always so for wallets with a password. */
  paper: boolean
  /** Where the passkey was the last time that it was used, for wallets that are made from one. */
  cloud: 'cloud' | 'pending' | null
  /** The connected apps. */
  apps: SavedApp[]
  permissions: SavedPermission[]
}
type Reading = { items: Holding[]; time: number; failed: boolean }
export type Status = 'starting' | 'insecure' | 'elsewhere' | 'broken' | 'empty' | 'locked' | 'open'
const fresh = (): WalletData => ({ version: 1, accounts: [{ name: t('mainAccount') }], current: 0, tokens: [], sent: {}, rpc: {}, etherscanKey: '', testnets: false, hidden: [], seen: {}, next: {}, paper: true, cloud: null, apps: [], permissions: [] })

class App {
  status = $state<Status>('starting')
  /** The passkey that opens this wallet. Null means a password. */
  passkey = $state<string | null>(null)
  data = $state<WalletData>(fresh())
  addresses = $state.raw<AccountAddresses[]>([])
  readings = $state.raw<Record<string, Reading>>({})
  /** What each network last said about its history. A slow one must not hold up the others. */
  pages = $state.raw<Record<string, HistoryPage>>({})
  online = $state(true)
  loading = $state(false)
  loadingHistory = $state(false)
  updateReady = $state(false)
  readonly version = __KUNCIRA_VERSION__
  #vault!: ReturnType<typeof openVault>
  #round = 0
  #asked = 0
  #poll: ReturnType<typeof setTimeout> | undefined
  readonly #checked = new Map<string, number>()
  /** The connections to apps follow the wallet: they open and close with it. */
  connections: { opened(): void; closed(): void; erasing(): Promise<void> } | undefined

  /** The EVM address stands for the whole account: its drawing comes from it. For receiving use `addressOn`. */
  address = $derived(this.addresses[this.data.current]?.evm ?? '0x')
  /** What the open account is on each family of networks. Its transfers are kept under these. */
  mine = $derived(Object.values(this.addresses[this.data.current] ?? {}))
  accountName = $derived(this.data.accounts[this.data.current]?.name ?? '')
  available = $derived(NETWORKS.filter((n) => !n.testnet || this.data.testnets))
  networks = $derived(this.available.filter((n) => !this.data.hidden.includes(n.id)))
  /** Networks where a token can be added. */
  tokenNetworks = $derived(this.networks.filter((n) => n.tokens.length))
  holdings = $derived(this.networks.flatMap((n) => this.readings[n.id]?.items ?? []))
  visible = $derived(this.holdings.filter((h) => h.balance > 0n || h.custom).sort((a, b) => this.#rank(b) - this.#rank(a)))
  totalCents = $derived(this.holdings.reduce((sum, h) => sum + (h.price && !h.network.testnet ? toCents(h.balance, h.decimals, h.price) : 0n), 0n))
  /** Coins that the total leaves out because no price is known. */
  unpriced = $derived(this.holdings.some((h) => h.balance > 0n && !h.price && !h.network.testnet))
  failing = $derived(this.networks.filter((n) => this.readings[n.id]?.failed))
  /** True only when every network answered, so an empty wallet is never shown by mistake. */
  complete = $derived(this.networks.every((n) => this.readings[n.id] && !this.readings[n.id]!.failed))
  oldest = $derived(Math.min(...this.networks.map((n) => this.readings[n.id]?.time ?? Infinity)))
  sent = $derived(this.mine.flatMap((a) => this.data.sent[a] ?? []))
  /** The addresses people can send to, each with the networks it serves. */
  receivers = $derived([...Map.groupBy(this.networks, (n) => this.addressOn(n))].map(([address, networks]) => ({ address, networks })))
  fetched = $derived.by(() => {
    const all: { items: HistoryItem[]; hidden: number; problems: Partial<Record<HistoryProblem, string[]>> } = { items: [], hidden: 0, problems: {} }
    for (const n of this.networks) {
      const page = this.pages[n.id]
      if (!page) continue
      all.items.push(...page.items)
      all.hidden += page.hidden
      if (page.problem) (all.problems[page.problem] ??= []).push(n.name)
    }
    return all
  })
  history = $derived(mergeHistory(this.sent, mergeHistory(this.fetched.items, this.mine.flatMap((a) => this.data.seen[a] ?? []))).filter((i) => this.networks.some((n) => n.id === i.networkId)))

  #rank(h: Holding) { return h.price && !h.network.testnet ? Number(toCents(h.balance, h.decimals, h.price)) + 1 : 0 }

  async start() {
    settings.apply()
    matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => settings.apply())
    if (!isSecureContext || !crypto.subtle || self !== top) { this.status = 'insecure'; return }
    // One tab at a time, so that two tabs never overwrite each other's data.
    if (!(await this.#claimTab())) { this.status = 'elsewhere'; return }
    this.online = navigator.onLine
    addEventListener('online', () => { this.online = true; void this.refresh() })
    addEventListener('offline', () => { this.online = false })
    this.#vault = openVault(() => this.#closed())
    try {
      await this.#vault.setIdle(settings.idleMinutes)
      this.passkey = await this.#vault.passkeyId()
      this.status = (await this.#vault.exists()) ? 'locked' : 'empty'
    } catch { this.status = 'broken'; return }
    setInterval(() => { if (!document.hidden && this.online && !this.loading) void this.refresh() }, 60_000)
    let last = 0
    const active = () => { if (this.status === 'open' && Date.now() - last > 5000) { last = Date.now(); void this.#vault.touch() } }
    for (const name of ['pointerdown', 'keydown', 'scroll', 'visibilitychange'] as const) addEventListener(name, active, { passive: true, capture: true })
  }
  #claimTab() {
    return new Promise<boolean>((resolve) => {
      if (!navigator.locks) return resolve(true)
      void navigator.locks.request('kuncira', { ifAvailable: true }, (lock) => { resolve(lock !== null); return lock ? new Promise(() => {}) : undefined })
    })
  }

  newPhrase = (words: 12 | 24) => this.#vault.newPhrase(words)
  async create(phrase: string, password: string) {
    await this.#vault.create(phrase, password, fresh())
    void navigator.storage?.persist?.()
    await this.#opened(fresh())
  }
  /** For a new wallet and for a restored one: both are made from what the passkey gave just now. */
  async createFromPasskey(passkey: OpenPasskey) {
    const data: WalletData = { ...fresh(), paper: false, cloud: passkey.backup }
    try { await this.#vault.createFromPasskey(passkey.id, { secret: passkey.secret, handle: passkey.handle }, data) } finally { passkey.secret.fill(0) }
    this.passkey = passkey.id
    void navigator.storage?.persist?.()
    await this.#opened(data)
  }
  /** False when the user said no. */
  async unlockWithPasskey() {
    const passkey = await readPasskey({ id: this.passkey! })
    if (!passkey) return false
    let data: WalletData
    try { data = (await this.#vault.unlockWithPasskey(passkey.secret)) as WalletData } finally { passkey.secret.fill(0) }
    const moved = data.cloud !== passkey.backup
    await this.#opened({ ...data, cloud: passkey.backup })
    if (moved) await this.save()
    return true
  }
  /** Null when the user said no. */
  async revealWithPasskey() {
    const passkey = await readPasskey({ id: this.passkey! })
    if (!passkey) return null
    try { return await this.#vault.revealWithPasskey(passkey.secret) } finally { passkey.secret.fill(0) }
  }
  async wroteDown() { this.data.paper = true; await this.save() }
  async unlock(password: string) { await this.#opened((await this.#vault.unlock(password)) as WalletData) }
  reveal = (password: string) => this.#vault.reveal(password)
  changePassword = (current: string, next: string) => this.#vault.changePassword(current, next)
  lock = () => this.#vault.lock()
  async erase() { await this.connections?.erasing(); await this.#vault.erase(); this.#closed(); location.hash = '#/'; location.reload() }
  setIdle(minutes: number) { settings.setIdle(minutes); return this.#vault.setIdle(minutes) }

  async #opened(data: WalletData) {
    this.addresses = await this.#vault.addresses(data.accounts.length)
    this.data = { ...fresh(), ...data }
    this.status = 'open'
    void this.refresh()
    void this.refreshHistory()
    this.#watch()
    this.connections?.opened()
  }
  #closed() {
    this.connections?.closed()
    this.#round++
    this.#asked++
    clearTimeout(this.#poll)
    forgetAccounts()
    this.data = fresh()
    this.addresses = []
    this.readings = {}
    this.pages = {}
    if (this.status === 'open') this.status = 'locked'
  }
  save = () => this.#vault.saveState($state.snapshot(this.data))

  async refresh(only?: Network) {
    if (this.status !== 'open') return
    const round = only ? this.#round : ++this.#round
    const [address, now] = [this.address, Date.now()]
    this.loading = true
    await Promise.all((only ? [only] : this.networks).map(async (network) => {
      let reading: Reading
      try {
        const chain = await this.chain(network)
        const owner = this.ownerOn(network)
        reading = { items: await readBalances(chain, network, owner, this.customTokens(network), this.chain), time: Date.now(), failed: false }
        await this.#move(owner, chain.next?.(owner))
      } catch { reading = { items: this.readings[network.id]?.items ?? [], time: this.readings[network.id]?.time ?? now, failed: true } }
      if (round === this.#round && address === this.address) this.readings = { ...this.readings, [network.id]: reading }
    }))
    if (round === this.#round) this.loading = false
  }
  /** What the open account is on this network, for reading and sending. */
  ownerOn = (network: Network): Owner => this.addresses[this.data.current]?.[network.family] ?? ''
  /** The address to receive on. */
  addressOn(network: Network): Address {
    const [owner, kind] = [this.ownerOn(network), kindOf(network)]
    return owner && kind.receive ? kind.receive(owner, this.data.next[owner] ?? 0) : owner
  }
  /** Remembers which address comes next, so that a used one is not shown again, also without a connection. */
  async #move(owner: Owner, next = 0) {
    if (this.status !== 'open' || !this.mine.includes(owner) || next <= (this.data.next[owner] ?? 0)) return
    this.data.next[owner] = next
    await this.save()
  }
  chain = (network: Network) => openChain(network, this.data.rpc[network.id])
  customTokens = (network: Network) => this.data.tokens.filter((e) => e.networkId === network.id).map((e) => $state.snapshot(e.token) as Token)

  async refreshHistory() {
    const [key, owner, now] = [this.data.etherscanKey, this.address, ++this.#asked]
    const current = () => this.status === 'open' && now === this.#asked
    this.loadingHistory = true
    if (!key) this.pages = Object.fromEntries(Object.entries(this.pages).filter(([id]) => networkById(id)?.family !== 'evm'))
    const add = (network: Network, page: HistoryPage) => { if (current() && owner === this.address) this.pages = { ...this.pages, [network.id]: page } }
    const etherscan = async () => {
      // One network after another: the free plan allows only a few calls per second.
      for (const network of this.networks.filter((n) => key && n.family === 'evm')) {
        if (!current()) return
        const page = await fetchHistory(network, owner, key, this.customTokens(network))
        add(network, page)
        if (page.problem === 'key' || page.problem === 'limit') return
        await new Promise((r) => setTimeout(r, 400))
      }
    }
    await Promise.all([etherscan(), ...this.networks.filter((n) => n.family !== 'evm').map(async (network) => {
      try {
        const from = this.ownerOn(network)
        const page = await (await this.chain(network)).history?.(from, this.customTokens(network), (hash) => !!this.data.seen[from]?.some((i) => i.hash === hash))
        if (page) add(network, page)
        // Only what is final, because the rest can still change or disappear.
        const final = network.shortHistory || network.keepsHistory ? page?.items.filter((i) => i.status !== 'pending') : []
        if (final?.length && current()) { this.data.seen[from] = mergeHistory(final, this.data.seen[from] ?? []).slice(0, 500); void this.save() }
      } catch { add(network, { items: [], hidden: 0, problem: 'offline' }) }
    })])
    if (current()) this.loadingHistory = false
  }

  async use(index: number) {
    if (!this.addresses[index] || index === this.data.current) return
    this.data.current = index
    this.readings = {}
    this.pages = {}
    await this.save()
    void this.refresh()
    void this.refreshHistory()
    this.#watch()
  }
  async addAccount() {
    // The addresses come first, so that a new name is never shown while the app still uses the old account.
    this.addresses = await this.#vault.addresses(this.data.accounts.length + 1)
    this.data.accounts.push({ name: t('accountN', { n: this.data.accounts.length + 1 }) })
    await this.use(this.data.accounts.length - 1)
  }
  async rename(index: number, name: string) {
    const account = this.data.accounts[index]
    if (account && name.trim()) { account.name = name.trim().slice(0, 30); await this.save() }
  }
  async addToken(network: Network, token: Token) { this.data.tokens.push({ networkId: network.id, token }); await this.save(); await this.refresh(network) }
  async removeToken(network: Network, asset: AssetId) {
    this.data.tokens = this.data.tokens.filter((e) => !(e.networkId === network.id && e.token.address === asset))
    await this.save()
    await this.refresh(network)
  }
  async setRpc(network: Network, url: string | null) {
    if (url) this.data.rpc[network.id] = url
    else delete this.data.rpc[network.id]
    await this.save()
    void this.refresh(network)
  }
  async setEtherscanKey(key: string) { this.data.etherscanKey = key.trim(); await this.save(); void this.refreshHistory() }
  async setTestnets(on: boolean) { this.data.testnets = on; await this.save(); void this.refresh(); void this.refreshHistory() }
  /** A hidden network is not shown, and its servers are not asked. */
  async showNetwork(network: Network, on: boolean) {
    this.data.hidden = this.data.hidden.filter((id) => id !== network.id)
    if (!on) this.data.hidden.push(network.id)
    await this.save()
    if (on) { void this.refresh(network); void this.refreshHistory() }
  }

  find = (networkId: string, asset: string) => this.holdings.find((h) => h.network.id === networkId && h.asset.toLowerCase() === asset.toLowerCase())
  ownAccount(address: Address) {
    const mine = ([family, owner]: [string, Owner]) => owner === address || KINDS[family as Family].owns?.(owner, address, (this.data.next[owner] ?? 0) + 20)
    const i = this.addresses.findIndex((a) => Object.entries(a).some(mine))
    return i < 0 ? undefined : this.data.accounts[i]?.name
  }
  /** Transfers from this account that the network has not settled. */
  waitingOn = (network: Network) => this.sent.filter((i) => i.networkId === network.id && i.status === 'pending').map((i) => i.hash)
  hasSentTo = (address: Address) => this.history.some((i) => i.direction === 'out' && !i.act && i.status !== 'failed' && (i.other === address || !!kindOf(networkById(i.networkId)!).same?.(i.other, address)))

  /** True when this account has used the contract, or given it permission, before. */
  hasUsed = (network: Network, address: Address) => this.sent.some((i) => i.act && i.networkId === network.id && i.status === 'success' && i.other === address)

  /** Reads the balances of the open account on one network now, also of a token that is not in the wallet. */
  balances = async (network: Network, extra?: Token) => readBalances(await this.chain(network), network, this.ownerOn(network), [...this.customTokens(network), ...(extra ? [extra] : [])], this.chain)

  /** Signs a text for an app, and makes sure that the right account did. */
  async signMessage(account: number, message: Hex): Promise<Hex> {
    const signature = await this.#vault.signMessage(account, message)
    if ((await recoverMessageAddress({ message: { raw: message }, signature })) !== this.addresses[account]?.evm) throw new Error('Signed by the wrong account')
    return signature
  }

  /** Signs structured data for an app, and makes sure that the right account did. */
  async signTypedData(account: number, text: string): Promise<Hex> {
    const signature = await this.#vault.signTypedData(account, text)
    if ((await recoverTypedDataAddress({ ...forSigning(readTypedData(text)), signature })) !== this.addresses[account]?.evm) throw new Error('Signed by the wrong account')
    return signature
  }

  async send(network: Network, holding: Holding, prepared: Prepared): Promise<string> {
    const [from, index] = [this.ownerOn(network), this.data.current]
    if (prepared.stale && Date.now() > prepared.stale - 30_000) throw new TransferError('expired')
    const chain = await this.chain(network)
    const { unsigned, expires, transfer: { to, amount, memo } } = (await chain.renew?.(prepared)) ?? prepared
    const signed = await this.#vault.sign(network.family, index, unsigned)
    return this.#pass(network, from, unsigned, signed, { direction: this.#isMine(network, from, to) ? 'self' : 'out', other: to, asset: holding.asset, symbol: holding.symbol, decimals: holding.decimals, amount: amount.toString(), expires, ...(memo ? { memo } : {}) })
  }
  /** Sends a call of a contract that the user has checked. `what` is how the history tells it. */
  async sendCall(network: Network, { unsigned, stale }: PreparedCall, what: Pick<HistoryItem, 'other' | 'asset' | 'symbol' | 'decimals' | 'amount'> & { act: NonNullable<HistoryItem['act']> }): Promise<string> {
    if (Date.now() > stale) throw new TransferError('expired')
    const from = this.ownerOn(network)
    const signed = await this.#vault.signCall(this.data.current, unsigned as Hex)
    return this.#pass(network, from, unsigned, signed, { direction: 'out', ...what })
  }
  /** Checks what was signed, records it and broadcasts it. The record is saved first, so a lost connection never hides a transaction. */
  async #pass(network: Network, from: Owner, unsigned: string, signed: string, what: Omit<HistoryItem, 'hash' | 'networkId' | 'time' | 'status'>): Promise<string> {
    const hash = await kindOf(network).verify(unsigned, signed, from)
    const item: HistoryItem = { hash, networkId: network.id, time: Date.now(), status: 'pending', ...what }
    this.data.sent[from] = [item, ...(this.data.sent[from] ?? [])].slice(0, 500)
    await this.save()
    try { await (await this.chain(network)).broadcast(signed) } catch (e) {
      if (e instanceof Refused) {
        this.data.sent[from] = (this.data.sent[from] ?? []).filter((i) => i.hash !== hash)
        await this.save()
        throw e
      }
    }
    this.#watch()
    return hash
  }
  async keepPermissions(list: SavedPermission[]) {
    const id = (p: SavedPermission) => [p.networkId, p.owner, p.kind, p.asset, p.spender, p.id].join(' ')
    const all = new Map(this.data.permissions.map((p) => [id(p), p]))
    for (const p of list) {
      // An older signature may stay valid for longer than the new permission.
      const usable = Math.max(all.get(id(p))?.usable ?? 0, p.usable ?? 0)
      all.delete(id(p))
      all.set(id(p), { ...p, ...(usable && { usable }) })
    }
    this.data.permissions = [...all.values()].slice(-300)
    await this.save()
  }
  async forgetPermissions(list: SavedPermission[]) {
    if (!list.length) return
    this.data.permissions = this.data.permissions.filter((p) => !list.includes(p))
    await this.save()
  }
  #isMine = (network: Network, owner: Owner, to: Address) => to === owner || !!kindOf(network).owns?.(owner, to, (this.data.next[owner] ?? 0) + 20)
  #watch() {
    clearTimeout(this.#poll)
    const pending = this.sent.filter((i) => i.status === 'pending')
    if (!pending.length || this.status !== 'open') return
    // Most transfers settle within seconds. Ask less often about one that is stuck.
    const fresh = pending.some((i) => Date.now() - i.time < 120_000)
    this.#poll = setTimeout(async () => {
      for (const { hash, networkId, expires, time } of pending) {
        const network = networkById(networkId)
        // Where blocks take minutes, asking every few seconds only wears out free servers.
        if (!network || Date.now() - (this.#checked.get(hash) ?? 0) < (network.pace ?? 0) * 1000) continue
        this.#checked.set(hash, Date.now())
        try {
          const outcome = await (await this.chain(network)).outcome({ hash, expires, time, owner: this.ownerOn(network) })
          const item = this.sent.find((i) => i.hash === hash && i.networkId === networkId)
          if (outcome.status === 'pending' || !item) continue
          item.status = outcome.status
          item.fee = outcome.fee.toString()
          await this.save()
          void this.refresh(network)
        } catch { /* try again on the next round */ }
      }
      this.#watch()
    }, fresh ? 3000 : 30_000)
  }
}
export const app = new App()

export const amountOf = (h: { balance: bigint; decimals: number }) => showAmount(h.balance, h.decimals, settings.separators)
export const valueOf = (h: Holding, amount = h.balance) => (h.price && !h.network.testnet ? showCents(toCents(amount, h.decimals, h.price), settings.separators) : null)
export const nameOf = (address: Address) => app.ownAccount(address) ?? shortAddress(address)
