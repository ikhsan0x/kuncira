// The state of the open wallet. Everything in `data` is stored encrypted by the vault worker.
import { showAmount, showCents, toCents } from './amount'
import { kindOf, openChain, readBalances, shortAddress } from './chain'
import { fetchHistory, mergeHistory } from './chain/etherscan'
import { type AssetId, type Network, networkById, NETWORKS, type Token } from './chain/networks'
import { type Address, type HistoryItem, type HistoryPage, type HistoryProblem, type Holding, type Prepared, Refused, TransferError } from './chain/types'
import { settings, t } from './settings.svelte'
import { openVault } from './vault/client'
import type { AccountAddresses } from './vault/signers'

export type WalletData = { version: 1; accounts: { name: string }[]; current: number; tokens: { networkId: string; token: Token }[]; sent: Record<string, HistoryItem[]>; rpc: Record<string, string>; etherscanKey: string; testnets: boolean; hidden: string[]
  /** Transfers seen on networks whose servers forget them, by address. */
  seen: Record<string, HistoryItem[]>
}
type Reading = { items: Holding[]; time: number; failed: boolean }
export type Status = 'starting' | 'insecure' | 'elsewhere' | 'broken' | 'empty' | 'locked' | 'open'
const fresh = (): WalletData => ({ version: 1, accounts: [{ name: t('mainAccount') }], current: 0, tokens: [], sent: {}, rpc: {}, etherscanKey: '', testnets: false, hidden: [], seen: {} })

class App {
  status = $state<Status>('starting')
  data = $state<WalletData>(fresh())
  addresses = $state.raw<AccountAddresses[]>([])
  readings = $state.raw<Record<string, Reading>>({})
  fetched = $state.raw<{ items: HistoryItem[]; hidden: number; problems: Partial<Record<HistoryProblem, string[]>> }>({ items: [], hidden: 0, problems: {} })
  online = $state(true)
  loading = $state(false)
  loadingHistory = $state(false)
  updateReady = $state(false)
  readonly version = __KUNCIRA_VERSION__
  #vault!: ReturnType<typeof openVault>
  #round = 0
  #asked = 0
  #poll: ReturnType<typeof setTimeout> | undefined

  /** The EVM address stands for the whole account: its drawing comes from it. For receiving and sending use `addressOn`. */
  address = $derived(this.addresses[this.data.current]?.evm ?? '0x')
  /** The addresses of the open account, one for each family. */
  mine = $derived(Object.values(this.addresses[this.data.current] ?? {}))
  accountName = $derived(this.data.accounts[this.data.current]?.name ?? '')
  available = $derived(NETWORKS.filter((n) => !n.testnet || this.data.testnets))
  networks = $derived(this.available.filter((n) => !this.data.hidden.includes(n.id)))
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
  async unlock(password: string) { await this.#opened((await this.#vault.unlock(password)) as WalletData) }
  reveal = (password: string) => this.#vault.reveal(password)
  changePassword = (current: string, next: string) => this.#vault.changePassword(current, next)
  lock = () => this.#vault.lock()
  async erase() { await this.#vault.erase(); this.#closed(); location.hash = '#/'; location.reload() }
  setIdle(minutes: number) { settings.setIdle(minutes); return this.#vault.setIdle(minutes) }

  async #opened(data: WalletData) {
    this.addresses = await this.#vault.addresses(data.accounts.length)
    this.data = { ...fresh(), ...data }
    this.status = 'open'
    void this.refresh()
    void this.refreshHistory()
    this.#watch()
  }
  #closed() {
    this.#round++
    this.#asked++
    clearTimeout(this.#poll)
    this.data = fresh()
    this.addresses = []
    this.readings = {}
    this.fetched = { items: [], hidden: 0, problems: {} }
    if (this.status === 'open') this.status = 'locked'
  }
  save = () => this.#vault.saveState($state.snapshot(this.data))

  async refresh(only?: Network) {
    if (this.status !== 'open') return
    const round = only ? this.#round : ++this.#round
    const [owner, now] = [this.address, Date.now()]
    this.loading = true
    await Promise.all((only ? [only] : this.networks).map(async (network) => {
      let reading: Reading
      try {
        const chain = await this.chain(network)
        reading = { items: await readBalances(chain, network, this.addressOn(network), this.customTokens(network), this.chain), time: Date.now(), failed: false }
      } catch { reading = { items: this.readings[network.id]?.items ?? [], time: this.readings[network.id]?.time ?? now, failed: true } }
      if (round === this.#round && owner === this.address) this.readings = { ...this.readings, [network.id]: reading }
    }))
    if (round === this.#round) this.loading = false
  }
  addressOn = (network: Network): Address => this.addresses[this.data.current]?.[network.family] ?? ''
  chain = (network: Network) => openChain(network, this.data.rpc[network.id])
  customTokens = (network: Network) => this.data.tokens.filter((e) => e.networkId === network.id).map((e) => $state.snapshot(e.token) as Token)

  async refreshHistory() {
    const [key, owner, now] = [this.data.etherscanKey, this.address, ++this.#asked]
    const current = () => this.status === 'open' && now === this.#asked
    this.loadingHistory = true
    const result: App['fetched'] = { items: [], hidden: 0, problems: {} }
    const add = (network: Network, page: HistoryPage) => {
      result.items.push(...page.items)
      result.hidden += page.hidden
      if (page.problem) (result.problems[page.problem] ??= []).push(network.name)
    }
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
        const page = await (await this.chain(network)).history?.(this.addressOn(network), this.customTokens(network))
        if (page) add(network, page)
        if (page?.items.length && network.shortHistory && current()) this.data.seen[this.addressOn(network)] = mergeHistory(page.items, this.data.seen[this.addressOn(network)] ?? []).slice(0, 500)
      } catch { add(network, { items: [], hidden: 0, problem: 'offline' }) }
    })])
    if (!current()) return
    if (owner === this.address && this.status === 'open') { this.fetched = result; if (this.networks.some((n) => n.shortHistory)) void this.save() }
    this.loadingHistory = false
  }

  async use(index: number) {
    if (!this.addresses[index] || index === this.data.current) return
    this.data.current = index
    this.readings = {}
    this.fetched = { items: [], hidden: 0, problems: {} }
    await this.save()
    void this.refresh()
    void this.refreshHistory()
    this.#watch()
  }
  async addAccount() {
    this.data.accounts.push({ name: t('accountN', { n: this.data.accounts.length + 1 }) })
    this.addresses = await this.#vault.addresses(this.data.accounts.length)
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
  ownAccount(address: Address) { const i = this.addresses.findIndex((a) => Object.values(a).includes(address)); return i < 0 ? undefined : this.data.accounts[i]?.name }
  hasSentTo = (address: Address) => this.history.some((i) => i.direction === 'out' && i.other === address && i.status !== 'failed')

  /** Signs, records and broadcasts. The record is saved first, so a lost connection never hides a transfer. */
  async send(network: Network, holding: Holding, prepared: Prepared): Promise<string> {
    const [from, index] = [this.addressOn(network), this.data.current]
    if (prepared.stale && Date.now() > prepared.stale - 30_000) throw new TransferError('expired')
    const chain = await this.chain(network)
    const { unsigned, expires, transfer: { to, amount } } = (await chain.renew?.(prepared)) ?? prepared
    const signed = await this.#vault.sign(network.family, index, unsigned)
    const hash = await kindOf(network).verify(unsigned, signed, from)
    const item: HistoryItem = { hash, networkId: network.id, direction: to === from ? 'self' : 'out', other: to, asset: holding.asset, symbol: holding.symbol, decimals: holding.decimals, amount: amount.toString(), time: Date.now(), status: 'pending', expires }
    this.data.sent[from] = [item, ...(this.data.sent[from] ?? [])].slice(0, 500)
    await this.save()
    try { await chain.broadcast(signed) } catch (e) {
      if (e instanceof Refused) {
        this.data.sent[from] = (this.data.sent[from] ?? []).filter((i) => i.hash !== hash)
        await this.save()
        throw e
      }
    }
    this.#watch()
    return hash
  }
  #watch() {
    clearTimeout(this.#poll)
    const pending = this.sent.filter((i) => i.status === 'pending')
    if (!pending.length || this.status !== 'open') return
    // Most transfers settle within seconds. Ask less often about one that is stuck.
    const fresh = pending.some((i) => Date.now() - i.time < 120_000)
    this.#poll = setTimeout(async () => {
      for (const { hash, networkId, expires, time } of pending) {
        const network = networkById(networkId)
        if (!network) continue
        try {
          const outcome = await (await this.chain(network)).outcome({ hash, expires, time })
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
