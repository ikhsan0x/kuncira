<script lang="ts">
  import { onDestroy } from 'svelte'
  import { goto } from '$app/navigation'
  import { app } from '#lib/app.svelte.ts'
  import { apps, type ConnectProblem, MOST_APPS } from '#lib/dapp/apps.svelte.ts'
  import { list, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import KeyMark from '#lib/ui/KeyMark.svelte'
  import MessageText from '#lib/ui/MessageText.svelte'
  import Note from '#lib/ui/Note.svelte'
  import Scanner from '#lib/ui/Scanner.svelte'
  const PROBLEMS = { link: 'connectBad', expired: 'connectExpired', relay: 'connectDown' } as const
  let link = $state('')
  let scanning = $state(false)
  let busy = $state(false)
  let problem = $state<ConnectProblem | null>(null)
  const offer = $derived(apps.offer)
  const allowed = $derived(!!offer?.honest && offer.networks.length > 0)
  const full = $derived(app.data.apps.length >= MOST_APPS)
  // Whoever leaves this page does not want the app.
  onDestroy(() => void apps.decline())

  async function open(e?: SubmitEvent) {
    e?.preventDefault()
    if (busy || !link.trim()) return
    busy = true
    problem = null
    problem = await apps.open(link)
    busy = false
    if (!problem) link = ''
  }
  async function connect() {
    busy = true
    problem = null
    try { await apps.connect(); await goto('#/apps', { replaceState: true }) } catch { problem = 'relay'; await apps.decline() }
    busy = false
  }
</script>

{#if scanning}<Scanner onlink={(found) => { link = found; scanning = false; void open() }} onclose={() => (scanning = false)} />{/if}
<Bar title={t('connectApp')} back="#/apps" onback={offer ? () => void apps.decline() : undefined} />
<main class="page">
  {#if offer}
    <h2 class="name">{t('offerTitle', { app: offer.name })}</h2>
    {#if !offer.honest}<Note bad>{t('otherSite', { host: offer.host ?? offer.name, login: offer.login ?? '' })}</Note>
    {:else}
      <Note icon="alert">{offer.host ? t('offerSite', { host: offer.host }) : t('offerNoSite')}</Note>
      {#if !allowed}<Note bad>{t('offerNone')}</Note>
      {:else}
        <section class="card stack tight"><div class="row between"><b>{app.accountName}</b><KeyMark address={app.address} width={66} /></div><FullAddress address={app.address} /></section>
        <p class="small muted">{t('offerSees')}</p>
        <dl class="facts"><div><dt>{t('networks')}</dt><dd>{list(offer.networks.map((n) => n.name))}</dd></div></dl>
        {#if offer.login && offer.message}<p>{t('offerLogin', { host: offer.login })}</p><MessageText text={offer.message} />{/if}
        {#if offer.missing}<p class="small muted">{t('offerMissing', { n: offer.missing })}</p>{/if}
      {/if}
    {/if}
    <div class="bottom stack tight">
      {#if allowed}<button type="button" class="btn" disabled={busy || !app.online} onclick={connect}><Icon name="link" size={20} width={2} />{t(busy ? 'connecting' : 'connectGo')}</button>{/if}
      <button type="button" class="btn line" disabled={busy} onclick={() => apps.decline()}>{t('refuse')}</button>
    </div>
  {:else if full}<Note icon="alert">{t('connectMany', { n: MOST_APPS })}</Note><a class="btn" href="#/apps">{t('apps')}</a>
  {:else}
    <p class="muted">{t('connectText')}</p>
    <form class="stack" onsubmit={open}>
      <div><label class="label" for="link">{t('connectLink')}</label>
        <div class={['field', { bad: problem }]}><input id="link" class="mono" bind:value={link} oninput={() => (problem = null)} placeholder="jabat:…" autocomplete="off" autocapitalize="off" spellcheck="false" aria-invalid={!!problem} aria-describedby="link-hint" /><button type="button" class="icon link-color" aria-label={t('scanApp')} onclick={() => (scanning = true)}><Icon name="scan" /></button></div>
        <div id="link-hint" aria-live="polite">{#if problem}<p class="hint bad"><Icon name="alert" size={18} width={2} /><span>{t(PROBLEMS[problem])}</span></p>{/if}</div></div>
      <button class="btn" disabled={busy || !link.trim() || !app.online}>{t(busy ? 'connecting' : 'next')}</button>
    </form>
  {/if}
</main>

<style>
  .name { font-size: 24px; line-height: 1.2; overflow-wrap: anywhere; }
  dt { flex: none; }
  .link-color { color: var(--link); }
</style>
