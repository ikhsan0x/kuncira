<script lang="ts">
  import { goto } from '$app/navigation'
  import { parseAmount, showExact } from '../amount'
  import { app } from '../app.svelte'
  import type { Chain, Holding, Prepared, PreparedCall } from '../chain/types'
  import { approve as approval } from '../chain/evm/read'
  import { apps, type Request } from '../dapp/apps.svelte'
  import { hostOf } from '../dapp/requests'
  import { isUnlimited, risksOf } from '../dapp/risks'
  import type { Key } from '../i18n'
  import { settings, t } from '../settings.svelte'
  import EffectsList from '../ui/EffectsList.svelte'
  import FullAddress from '../ui/FullAddress.svelte'
  import Icon from '../ui/Icon.svelte'
  import MessageText from '../ui/MessageText.svelte'
  import Note from '../ui/Note.svelte'
  import { countOf, type Given, labelOf } from '../ui/permission'
  import PermissionFacts from '../ui/PermissionFacts.svelte'
  import { callProblem, describeFee, describeTransfer, transferProblem } from '../ui/transfer'
  import TransferFacts from '../ui/TransferFacts.svelte'
  /** What a connected app asks for. It covers whatever the user was doing. */
  let { request }: { request: Request } = $props()
  // One request has one sheet. It is kept here, because the property is gone as soon as the request has its answer.
  // svelte-ignore state_referenced_locally
  const asked = request
  const { from, ask, account } = asked
  const [host, name] = [from && hostOf(from.url), from?.name ?? 'Kuncira']
  const foreign = ask.kind === 'message' && ask.login !== undefined && ask.login !== host
  const owner = app.data.accounts[account]?.name ?? ''
  /** Every request but a text belongs to a network. */
  const network = 'network' in ask ? ask.network : undefined
  /** Texts can be signed for any account. The rest needs balances, and those are read for the open one. */
  const checked = ask.kind === 'transfer' || ask.kind === 'approve' || ask.kind === 'call' || ask.kind === 'data'

  let dialog: HTMLDialogElement
  let heading: HTMLHeadingElement
  let busy = $state(false)
  let error = $state('')
  let warning = $state<'tokenWarn' | 'tokenUnsupported' | 'askUnknown' | 'askRefreshed' | null>(null)
  let review = $state.raw<{ prepared: Prepared; holding: Holding; native: Holding } | null>(null)
  let trial = $state.raw<{ prepared: PreparedCall; holdings: Holding[]; native: Holding } | null>(null)
  let permits = $state.raw<(Given & { balance: bigint; unknown: boolean })[] | null>(null)
  /** For a permission: the token, how much of it the app may take, and the field to change that. */
  let token = $state.raw<Holding | null>(null)
  let limit = $state<bigint | null>(null)
  let typed = $state<string | null>(null)
  /** The second yes, where one is needed. */
  let sure = $state(false)
  /** A sheet can appear under a finger that was about to press something else, so its button works only a moment later. */
  let ready = $state(false)
  const switched = $derived(app.data.current === account)
  const view = $derived(review && describeTransfer(review.prepared, review.holding, review.native))
  const fee = $derived(trial && describeFee(trial.prepared.maxFee, trial.native))
  const risks = $derived.by((): Key[] => {
    // Bytes without a meaning can be a yes to anything, for example to a transfer from an account that several people share.
    if (ask.kind === 'message') return ask.text || foreign ? [] : ['messageBytes']
    if (trial) { const { permissions, changes, quiet } = trial.prepared.effects; return risksOf(permissions, changes, quiet && !!from) }
    return permits ? [...risksOf(permits), ...(ask.kind === 'data' && ask.more ? ['riskData' as const] : [])] : []
  })
  const effects = $derived(trial?.prepared.effects)
  /** False when a permission is taken back. */
  const gives = $derived(ask.kind !== 'approve' || (effects ? effects.permissions.length > 0 : ask.amount > 0n))
  /** Whoever gets permission by a signature is a contract that this account has used before. */
  const used = $derived(!!permits?.every((p) => app.hasUsed(network!, p.spender)))
  const shown = $derived(!checked || !!review || !!trial || !!permits)
  const amount = $derived(typed === null || !token ? null : parseAmount(typed.replace(settings.separators.decimal, '.'), token.decimals))
  const title = $derived(
    ask.kind === 'transfer' ? t('askSend', { app: name })
    : !from ? t('askRevoke')
    : ask.kind === 'approve' ? (gives ? t('askApprove', { app: name }) : t('askRevoke'))
    : ask.kind === 'call' ? t('askCall', { app: name })
    : ask.kind === 'data' ? t(ask.permits.length ? 'askApprove' : 'askData', { app: name })
    : ask.kind === 'unsupported' ? t('askOther')
    : ask.login !== undefined && !foreign ? t('askLogin', { app: name, host: ask.login })
    : t('askMessage', { app: name }))

  $effect(() => { dialog.showModal(); heading.focus() })
  $effect(() => {
    if (!shown) return
    const timer = setTimeout(() => (ready = true), 600)
    return () => { clearTimeout(timer); ready = false }
  })
  $effect(() => { if (checked && switched) void prepare() })

  async function prepare() {
    error = ''
    sure = false
    review = trial = permits = null
    if (ask.kind === 'transfer') await prepareTransfer(ask)
    else if (ask.kind === 'data') await readTokens(ask)
    else if (ask.kind === 'approve' || ask.kind === 'call') await tryOut(ask)
  }

  /** Works out the fee, and reads the token from its contract if Kuncira does not know it. */
  async function prepareTransfer({ network, asset, to, amount }: Extract<Request['ask'], { kind: 'transfer' }>) {
    let holding: Holding | undefined
    try {
      const chain = await app.chain(network)
      const known = asset === 'native' || [...network.tokens, ...app.customTokens(network)].some((k) => k.address === asset)
      const found = known ? null : await chain.lookup(asset)
      if (!known && !found) { error = t('askNoToken'); return }
      if (found?.problem === 'impostor') { error = t('askImpostor'); return }
      if (found) warning = found.problem === 'unsupported' ? 'tokenUnsupported' : 'askUnknown'
      const all = await app.balances(network, found?.token)
      holding = all.find((h) => h.asset === asset)
      const native = all.find((h) => h.asset === 'native')
      if (!holding || !native) throw new Error('The balance could not be read')
      review = { holding, native, prepared: await chain.prepare({ from: app.ownerOn(network), to, holding, native, amount, speed: 'normal', pending: app.waitingOn(network), memo: '' }) }
    } catch (e) { error = holding ? transferProblem(e, holding).text : t('prepareFailed', { network: network.name }) }
  }

  /** The token of a permission. Null for a collection of NFTs, where the amount is the number of one of them. */
  async function tokenOf(chain: Chain, asset: string): Promise<Holding | null> {
    const known = [...network!.tokens, ...app.customTokens(network!)].some((k) => k.address === asset)
    const found = known ? null : await chain.lookup(asset)
    if (!known && !found) return null
    return (await app.balances(network!, found?.token)).find((h) => h.asset === asset) ?? null
  }

  /** Lets the servers try the call. A permission is first cut down to what the user has. */
  async function tryOut(ask: Extract<Request['ask'], { kind: 'approve' | 'call' }>) {
    const { network } = ask
    try {
      const chain = await app.chain(network)
      if (ask.kind === 'approve') {
        token ??= await tokenOf(chain, ask.token)
        if (token) limit ??= ask.amount < token.balance ? ask.amount : token.balance
        if (token && !limit && ask.amount) { typed = ''; return }
      }
      const call = ask.kind === 'call' ? ask.call : { to: ask.token, value: 0n, data: approval(ask.spender, limit ?? ask.amount) }
      const holdings = await app.balances(network)
      const native = holdings.find((h) => h.asset === 'native')!
      trial = { holdings, native, prepared: await chain.prepareCall!({ ...call, from: app.ownerOn(network), native, custom: app.customTokens(network) }) }
    } catch (e) { error = callProblem(e, network) }
  }

  /** Reads what the tokens are that a signature gives away. */
  async function readTokens({ network, permits: list }: Extract<Request['ask'], { kind: 'data' }>) {
    try {
      const chain = await app.chain(network)
      const read = await Promise.all(list.map(async (p) => {
        const [holding, contract] = await Promise.all([tokenOf(chain, p.token), p.amount === 0n || chain.isContract!(p.spender)])
        return { ...p, asset: p.token, contract, balance: holding?.balance ?? 0n, unknown: !network.tokens.some((k) => k.address === p.token), info: { symbol: holding?.symbol ?? '', name: holding?.name ?? '', decimals: holding?.decimals ?? null } }
      }))
      if (read.some((p) => !p.contract)) error = t('callStranger')
      else permits = read
    } catch (e) { error = callProblem(e, network) }
  }

  function changeLimit(e: SubmitEvent) {
    e.preventDefault()
    if (amount === null || busy) return
    limit = amount
    typed = null
    void prepare()
  }

  async function approve() {
    if (busy || !ready || foreign || (risks.length && !sure)) return
    busy = asked.deciding = true
    error = ''
    try {
      if (ask.kind === 'message') asked.answer(await app.signMessage(account, ask.message))
      else if (ask.kind === 'data' && permits) {
        const signature = await app.signTypedData(account, ask.text)
        await remember(permits.filter((p) => p.kind !== 'once'))
        asked.answer(signature)
      } else if (ask.kind === 'transfer' && review && switched) {
        const hash = await app.send(ask.network, review.holding, review.prepared)
        asked.answer(hash)
        await goto(`#/tx/${ask.network.id}/${hash}`)
      } else if ((ask.kind === 'approve' || ask.kind === 'call') && trial && switched) {
        // What was true a minute ago may not be true any more, so the user sees a new trial instead.
        if (Date.now() > trial.prepared.stale) { warning = 'askRefreshed'; await prepare() } else {
          const { prepared } = trial
          const hash = await app.sendCall(ask.network, prepared, story(prepared))
          await remember(prepared.effects.permissions)
          asked.answer(hash)
          await goto(`#/tx/${ask.network.id}/${hash}`)
        }
      }
    } catch (e) {
      error = t(ask.kind === 'message' || ask.kind === 'data' ? 'signFailed' : 'sendFailed', { reason: (e as Error).message })
      review = trial = null
    }
    busy = asked.deciding = false
  }
  /** How the history tells what was approved. */
  function story({ call }: PreparedCall): Parameters<typeof app.sendCall>[2] {
    const { native } = network!
    if (ask.kind === 'approve' && token) return { act: limit ? 'approve' : 'revoke', other: ask.spender, asset: token.asset, symbol: token.symbol, decimals: token.decimals, amount: String(limit) }
    return { act: 'call', other: call.to, asset: 'native', symbol: native.symbol, decimals: native.decimals, amount: String(call.value) }
  }
  const remember = (list: Given[]) => app.keepPermissions(list.filter((p) => p.amount > 0n).map(({ kind, asset, spender, id, info, usable }) => ({
    networkId: network!.id, owner: app.ownerOn(network!), kind: kind as Exclude<Given['kind'], 'once'>, asset, spender, symbol: labelOf(info, asset), decimals: info.decimals, app: name, time: Date.now(), ...(id !== undefined && { id: String(id) }), ...(usable !== undefined && { usable }),
  })))
  const refuse = () => { if (!busy) asked.refuse() }
</script>

<dialog bind:this={dialog} aria-labelledby="request" oncancel={(e) => { if (busy) e.preventDefault() }} onclose={refuse}>
  <div class="stack sheet">
    <header><h1 id="request" tabindex="-1" bind:this={heading}>{title}</h1>{#if from}<p class="muted small">{host ? t('askFrom', { host }) : t('offerNoSite')}</p>{/if}</header>
    {#if ask.kind === 'message'}
      {#if foreign}<Note bad>{t('otherSite', { host: host ?? name, login: ask.login ?? '' })}</Note>{/if}
      <MessageText text={ask.text} bytes={ask.message} />
      {#if !foreign && ask.text}<Note icon="alert">{t('messageText')}</Note>{/if}
      <dl class="facts"><div><dt>{t('from')}</dt><dd>{owner}</dd></div></dl>
    {:else if ask.kind === 'unsupported'}<Note icon="x">{t('askOtherText', { app: name })}</Note>
    {:else if !switched}<Note icon="users">{t('askSwitch', { account: owner })}</Note>
    {:else if view && review}
      {#if warning}<Note bad>{t(warning)}</Note>{/if}
      <TransferFacts {view} notes={review.prepared.notes ?? []} holding={review.holding} native={review.native} />
    {:else if typed !== null && token && ask.kind === 'approve'}
      <form id="limit" class="stack tight" onsubmit={changeLimit}>
        {#if !token.balance}<Note>{t('limitNone', { symbol: token.symbol })}</Note>{/if}
        <label class="label" for="most">{t('limitLabel')}</label>
        <div class={['field', { bad: typed && amount === null }]}><input id="most" inputmode="decimal" bind:value={typed} placeholder="0" autocomplete="off" aria-invalid={!!typed && amount === null} /><b class="muted unit">{token.symbol}</b></div>
      </form>
    {:else if trial && effects && fee && (ask.kind === 'approve' || ask.kind === 'call')}
      {#if warning}<Note bad>{t(warning)}</Note>{/if}
      {#if ask.kind === 'call' || effects.changes.length}<EffectsList changes={effects.changes} holdings={trial.holdings} />{/if}
      {#each effects.permissions as p (`${p.kind} ${p.asset} ${p.spender} ${p.id}`)}<PermissionFacts permission={p} unknown={p.info.problem !== 'known'} />{/each}
      {#if ask.kind === 'approve' && token && ask.amount}
        {#if limit !== null && ask.amount > limit}<p class="small muted">{t('limitAsked', { amount: isUnlimited(ask.amount) ? t('permUnlimited', { symbol: token.symbol }) : countOf(ask.amount, { symbol: token.symbol, decimals: token.decimals }, token.asset) })}</p>{/if}
        <button type="button" class="link" disabled={busy} onclick={() => (typed = showExact(limit ?? 0n, token!.decimals, { group: '', decimal: settings.separators.decimal }))}>{t('limitEdit')}</button>
      {/if}
      {#if ask.kind === 'approve' && !effects.permissions.length}<div class="card stack tight"><h2>{t('txSpender')}</h2><FullAddress address={ask.spender} /></div>{/if}
      {#if ask.kind === 'call'}
        <div class="card stack tight"><h2>{t('callContract')}</h2><FullAddress address={trial.prepared.call.to} /></div>
        {#if from}<Note icon={app.hasUsed(ask.network, trial.prepared.call.to) ? 'check' : 'alert'}>{t(app.hasUsed(ask.network, trial.prepared.call.to) ? 'contractUsed' : 'contractNew')}</Note>{/if}
      {:else if effects.permissions.length}<Note icon={app.hasUsed(ask.network, ask.spender) ? 'check' : 'alert'}>{t(app.hasUsed(ask.network, ask.spender) ? 'contractUsed' : 'contractNew')}</Note>{/if}
      {#if ask.network.testnet}<Note icon="alert">{t('testCoins')}</Note>{/if}
      {#if fee.high}<Note bad>{t('highFee')}</Note>{/if}
      <dl class="facts">
        <div><dt>{t('from')}</dt><dd>{owner}</dd></div>
        <div><dt>{t('network')}</dt><dd>{ask.network.name}</dd></div>
        <div><dt>{t('maxFee')}</dt><dd>{fee.fee}{#if fee.feeValue}, <span class="nowrap">{fee.feeValue}</span>{/if}</dd></div>
      </dl>
      <details><summary>{t('callData')}</summary><p class="mono data">{trial.prepared.call.data}</p></details>
    {:else if permits && ask.kind === 'data'}
      {#each permits as p, i (i)}<PermissionFacts permission={p} unknown={p.unknown} />{/each}
      {#if permits.length}
        <Note icon={used ? 'check' : 'alert'}>{t(used ? 'contractUsed' : 'contractNew')}</Note><Note>{t('permFree')}</Note>
      {/if}
      {#if ask.more}<MessageText text={ask.lines} label={t('dataFull')} code />
      {:else}<details><summary>{t('dataFull')}</summary><MessageText text={ask.lines} label={t('dataFull')} code bare /></details>{/if}
      <dl class="facts"><div><dt>{t('from')}</dt><dd>{owner}</dd></div>{#if ask.chainId !== undefined}<div><dt>{t('network')}</dt><dd>{ask.network.name}</dd></div>{/if}</dl>
    {:else if !error}<p class="muted" role="status">{t(ask.kind === 'approve' || ask.kind === 'call' ? 'trying' : 'preparing')}</p>{/if}
    {#if risks.length && (switched || !checked) && typed === null}
      {#each risks as risk (risk)}<Note bad>{t(risk)}</Note>{/each}
      <label class="sure"><input type="checkbox" bind:checked={sure} disabled={busy} /><span>{t('riskSure')}</span></label>
    {/if}
    {#if error}<Note bad>{error}</Note>{/if}

    <div class="bottom stack tight">
      {#if view && review}<p class="small muted center">{t('irreversible')}</p>
        <button type="button" class="btn" disabled={busy || !ready || !app.online} onclick={approve}><Icon name="send" size={20} width={2} />{busy ? t('sending') : t('sendNow', { amount: view.amount, symbol: review.holding.symbol })}</button>
      {:else if ask.kind === 'message' && !foreign}<button type="button" class="btn" disabled={busy || !ready || (risks.length > 0 && !sure)} onclick={approve}>{t(busy ? 'signing' : 'signNow')}</button>
      {:else if checked && !switched}<button type="button" class="btn" onclick={() => app.use(account)}>{t('askSwitchGo', { account: owner })}</button>
      {:else if typed !== null}<button form="limit" class="btn" disabled={!amount}>{t('limitUse')}</button>
      {:else if trial}<p class="small muted center">{t('irreversible')}</p>
        <button type="button" class="btn" disabled={busy || !ready || !app.online || (risks.length > 0 && !sure)} onclick={approve}>{t(busy ? 'sending' : !from || !gives ? 'askRevoke' : ask.kind === 'approve' ? 'approvePermit' : 'approveCall')}</button>
      {:else if permits}<button type="button" class="btn" disabled={busy || !ready || (risks.length > 0 && !sure)} onclick={approve}>{t(busy ? 'signing' : permits.length ? 'approvePermit' : 'signNow')}</button>
      {:else if checked && error}<button type="button" class="btn line" onclick={prepare}>{t('retry')}</button>{/if}
      <button type="button" class="btn line" disabled={busy} onclick={refuse}>{t(ask.kind === 'unsupported' || !from ? 'close' : 'refuse')}</button>
      <div class="row between"><span class="small muted">{#if apps.waiting.length > 1}{t('askMore', { n: apps.waiting.length - 1 })}{/if}</span>{#if from}<button type="button" class="link danger" disabled={busy} onclick={() => apps.disconnect(from.id)}>{t('disconnectApp', { app: name })}</button>{/if}</div>
    </div>
  </div>
</dialog>

<style>
  dialog { width: 100%; max-width: none; height: 100%; max-height: none; margin: 0; padding: 0; border: 0; background: var(--background); color: var(--text); }
  dialog::backdrop { background: rgb(0 0 0 / 0.5); }
  .sheet { gap: 16px; min-height: 100%; padding: 22px 20px max(12px, env(safe-area-inset-bottom)); }
  h1 { font-size: 24px; outline: 0; overflow-wrap: anywhere; }
  header { display: grid; gap: 4px; }
  h2 { font-size: 15px; font-weight: 600; color: var(--text-muted); }
  .btn { width: 100%; }
  .unit { padding-right: 12px; }
  .link:not(.danger) { align-self: flex-start; margin-top: -14px; }
  summary { min-height: var(--target); align-content: center; color: var(--link); font-size: 15px; font-weight: 600; cursor: pointer; }
  .data { max-height: 30vh; overflow-y: auto; font-size: 13px; overflow-wrap: anywhere; }
  .sure { display: flex; align-items: center; gap: 12px; min-height: var(--target); font-weight: 600; cursor: pointer; }
  .sure input { flex: none; width: 24px; height: 24px; margin: 0; accent-color: var(--button); }
  @media (min-width: 900px) {
    dialog { width: 520px; height: fit-content; max-height: calc(100dvh - 48px); margin: auto; border-radius: var(--radius-panel); }
    .sheet { min-height: 0; padding: 26px 30px 18px; }
  }
</style>
