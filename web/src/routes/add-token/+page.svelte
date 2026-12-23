<script lang="ts">
  import { goto } from '$app/navigation'
  import { app } from '#lib/app.svelte.ts'
  import { checkContract, kindOf } from '#lib/chain/index.ts'
  import type { FoundToken } from '#lib/chain/types.ts'
  import { t } from '#lib/settings.svelte.ts'
  import { addressProblem } from '#lib/ui/address-text.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Coin from '#lib/ui/Coin.svelte'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import Note from '#lib/ui/Note.svelte'
  import Scanner from '#lib/ui/Scanner.svelte'
  let networkId = $state(app.tokenNetworks[0]?.id)
  let text = $state('')
  let busy = $state(false)
  let scanning = $state(false)
  let found = $state.raw<FoundToken | null>(null)
  let error = $state('')
  const network = $derived(app.tokenNetworks.find((n) => n.id === networkId)!)
  const reset = () => { found = null; error = '' }
  const exists = $derived(!!found && (found.problem === 'known' || app.data.tokens.some((e) => e.networkId === networkId && e.token.address === found!.token.address)))

  async function find(e?: SubmitEvent) {
    e?.preventDefault()
    reset()
    const check = checkContract(network, text)
    if (!check.address) { error = addressProblem(check, network, text); return }
    busy = true
    try {
      found = await (await app.chain(network)).lookup(check.address)
      if (!found) error = t('tokenNone', { network: network.name })
    } catch { error = t('prepareFailed', { network: network.name }) }
    busy = false
  }
</script>

{#if scanning}<Scanner {network} onaddress={(a) => { text = a; scanning = false; void find() }} onclose={() => (scanning = false)} />{/if}
<Bar title={t('addToken')} />
<main class="page">
  <form class="stack" onsubmit={find}>
    <div><label class="label" for="net">{t('network')}</label><div class="field"><select id="net" bind:value={networkId} onchange={reset}>{#each app.tokenNetworks as n (n.id)}<option value={n.id}>{n.name}</option>{/each}</select><Icon name="down" size={20} /></div></div>
    <div><label class="label" for="contract">{t('contract')}</label>
      <div class={['field', { bad: error }]}><input id="contract" class="mono" bind:value={text} oninput={reset} placeholder="{kindOf(network).start || network.name}…" autocomplete="off" autocapitalize="off" spellcheck="false" /><button type="button" class="icon" aria-label={t('scan')} onclick={() => (scanning = true)}><Icon name="scan" /></button></div>
      {#if error}<p class="hint bad" role="alert">{error}</p>{/if}</div>
    {#if !found}<button class="btn" disabled={busy || !text.trim()}>{busy ? t('working') : t('tokenFind')}</button>{/if}
  </form>
  {#if found}
    <section class="card stack tight"><div class="row"><Coin symbol={found.token.symbol} size={44} /><div><h2>{found.token.name}</h2><p class="muted small">{t('tokenDecimals', { symbol: found.token.symbol, n: found.token.decimals })}</p></div></div><FullAddress address={found.token.address} /></section>
    {#if exists}<Note icon="check">{t('tokenKnown')}</Note>
    {:else}
      <Note bad>{t(found.problem === 'unsupported' ? 'tokenUnsupported' : found.problem === 'impostor' ? 'tokenImpostor' : 'tokenWarn')}</Note>
      {#if found.problem !== 'unsupported'}<button type="button" class="btn end" onclick={async () => { await app.addToken(network, found!.token); await goto('#/') }}>{t('tokenAdd', { symbol: found.token.symbol })}</button>{/if}
    {/if}
  {/if}
</main>

<style>
  h2 { font-size: 17px; }
  .end { margin-top: auto; }
</style>
