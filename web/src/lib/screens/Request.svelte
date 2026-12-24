<script lang="ts">
  import { goto } from '$app/navigation'
  import { app } from '../app.svelte'
  import type { Holding, Prepared } from '../chain/types'
  import { apps, type Request } from '../dapp/apps.svelte'
  import { hostOf } from '../dapp/requests'
  import { t } from '../settings.svelte'
  import Icon from '../ui/Icon.svelte'
  import MessageText from '../ui/MessageText.svelte'
  import Note from '../ui/Note.svelte'
  import { describeTransfer, transferProblem } from '../ui/transfer'
  import TransferFacts from '../ui/TransferFacts.svelte'
  /** What a connected app asks for. It covers whatever the user was doing. */
  let { request }: { request: Request } = $props()
  // One request has one sheet. It is kept here, because the property is gone as soon as the request has its answer.
  // svelte-ignore state_referenced_locally
  const asked = request
  const { from, ask } = asked
  const [host, name] = [hostOf(from.url), from.name]
  const foreign = ask.kind === 'message' && ask.login !== undefined && ask.login !== host

  let dialog: HTMLDialogElement
  let heading: HTMLHeadingElement
  let busy = $state(false)
  let error = $state('')
  let warning = $state<'tokenWarn' | 'tokenUnsupported' | 'askUnknown' | null>(null)
  let review = $state.raw<{ prepared: Prepared; holding: Holding; native: Holding } | null>(null)
  /** A sheet can appear under a finger that was about to press something else, so its button works only a moment later. */
  let ready = $state(false)
  const switched = $derived(app.data.current === from.account)
  const view = $derived(review && describeTransfer(review.prepared, review.holding, review.native))
  const title = $derived(
    ask.kind === 'transfer' ? t('askSend', { app: name })
    : ask.kind === 'unsupported' ? t('askOther')
    : ask.login !== undefined && !foreign ? t('askLogin', { app: name, host: ask.login })
    : t('askMessage', { app: name }))

  $effect(() => { dialog.showModal(); heading.focus() })
  $effect(() => {
    if (ask.kind === 'transfer' && !review) return
    const timer = setTimeout(() => (ready = true), 600)
    return () => { clearTimeout(timer); ready = false }
  })
  $effect(() => { if (ask.kind === 'transfer' && switched) void prepare() })

  /** Works out the fee, and reads the token from its contract if Kuncira does not know it. */
  async function prepare() {
    if (ask.kind !== 'transfer') return
    const { network, asset, to, amount } = ask
    error = ''
    review = null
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

  async function approve() {
    if (busy || !ready || foreign) return
    busy = asked.deciding = true
    error = ''
    try {
      if (ask.kind === 'message') asked.answer(await app.signMessage(from.account, ask.message))
      else if (ask.kind === 'transfer' && review && switched) {
        const hash = await app.send(ask.network, review.holding, review.prepared)
        asked.answer(hash)
        await goto(`#/tx/${ask.network.id}/${hash}`)
      }
    } catch (e) {
      error = t(ask.kind === 'transfer' ? 'sendFailed' : 'signFailed', { reason: (e as Error).message })
      review = null
    }
    busy = asked.deciding = false
  }
  const refuse = () => { if (!busy) asked.refuse() }
</script>

<dialog bind:this={dialog} aria-labelledby="request" oncancel={(e) => { if (busy) e.preventDefault() }} onclose={refuse}>
  <div class="stack sheet">
    <header><h1 id="request" tabindex="-1" bind:this={heading}>{title}</h1><p class="muted small">{host ? t('askFrom', { host }) : t('offerNoSite')}</p></header>
    {#if ask.kind === 'message'}
      {#if foreign}<Note bad>{t('otherSite', { host: host ?? name, login: ask.login ?? '' })}</Note>{/if}
      <MessageText text={ask.text} bytes={ask.message} />
      {#if !foreign}<Note bad={!ask.text} icon="alert">{t(ask.text ? 'messageText' : 'messageBytes')}</Note>{/if}
      <dl class="facts"><div><dt>{t('from')}</dt><dd>{app.data.accounts[from.account]?.name}</dd></div></dl>
    {:else if ask.kind === 'unsupported'}<Note icon="x">{t('askOtherText', { app: name })}</Note>
    {:else if !switched}<Note icon="users">{t('askSwitch', { account: app.data.accounts[from.account]?.name ?? '' })}</Note>
    {:else if view && review}
      {#if warning}<Note bad>{t(warning)}</Note>{/if}
      <TransferFacts {view} notes={review.prepared.notes ?? []} holding={review.holding} native={review.native} />
    {:else if !error}<p class="muted" role="status">{t('preparing')}</p>{/if}
    {#if error}<Note bad>{error}</Note>{/if}

    <div class="bottom stack tight">
      {#if view && review}<p class="small muted center">{t('irreversible')}</p>
        <button type="button" class="btn" disabled={busy || !ready || !app.online} onclick={approve}><Icon name="send" size={20} width={2} />{busy ? t('sending') : t('sendNow', { amount: view.amount, symbol: review.holding.symbol })}</button>
      {:else if ask.kind === 'message' && !foreign}<button type="button" class="btn" disabled={busy || !ready} onclick={approve}>{t(busy ? 'signing' : 'signNow')}</button>
      {:else if ask.kind === 'transfer' && !switched}<button type="button" class="btn" onclick={() => app.use(from.account)}>{t('askSwitchGo', { account: app.data.accounts[from.account]?.name ?? '' })}</button>
      {:else if ask.kind === 'transfer' && error}<button type="button" class="btn line" onclick={prepare}>{t('retry')}</button>{/if}
      <button type="button" class="btn line" disabled={busy} onclick={refuse}>{t(ask.kind === 'unsupported' ? 'close' : 'refuse')}</button>
      <div class="row between"><span class="small muted">{#if apps.waiting.length > 1}{t('askMore', { n: apps.waiting.length - 1 })}{/if}</span><button type="button" class="link danger" disabled={busy} onclick={() => apps.disconnect(from.id)}>{t('disconnectApp', { app: name })}</button></div>
    </div>
  </div>
</dialog>

<style>
  dialog { width: 100%; max-width: none; height: 100%; max-height: none; margin: 0; padding: 0; border: 0; background: var(--background); color: var(--text); }
  dialog::backdrop { background: rgb(0 0 0 / 0.5); }
  .sheet { gap: 16px; min-height: 100%; padding: 22px 20px max(12px, env(safe-area-inset-bottom)); }
  h1 { font-size: 24px; outline: 0; overflow-wrap: anywhere; }
  header { display: grid; gap: 4px; }
  .btn { width: 100%; }
  @media (min-width: 900px) {
    dialog { width: 520px; height: fit-content; max-height: calc(100dvh - 48px); margin: auto; border-radius: var(--radius-panel); }
    .sheet { min-height: 0; padding: 26px 30px 18px; }
  }
</style>
