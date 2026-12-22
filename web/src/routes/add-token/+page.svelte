<script lang="ts">
  import type { Address } from 'viem'
  import { goto } from '$app/navigation'
  import { app } from '#lib/app.svelte.ts'
  import { checkAddress } from '#lib/address.ts'
  import { lookupToken } from '#lib/chain/balances.ts'
  import { connect } from '#lib/chain/client.ts'
  import type { Key } from '#lib/i18n.ts'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Coin from '#lib/ui/Coin.svelte'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import Note from '#lib/ui/Note.svelte'
  import Scanner from '#lib/ui/Scanner.svelte'
  let networkId = $state(app.networks[0]!.id)
  let text = $state('')
  let busy = $state(false)
  let scanning = $state(false)
  let found = $state.raw<Awaited<ReturnType<typeof lookupToken>>>(null)
  let error = $state('')
  const network = $derived(app.networks.find((n) => n.id === networkId)!)
  const problems: Record<string, Key> = { prefix: 'addrPrefix', short: 'addrShort', long: 'addrLong', character: 'addrCharacter', checksum: 'addrChecksum', zero: 'addrZero' }
  const reset = () => { found = null; error = '' }
  const exists = $derived(!!found && (found.problem === 'known' || app.data.tokens.some((e) => e.networkId === networkId && e.token.address === found!.token.address)))

  async function find(e?: SubmitEvent) {
    e?.preventDefault()
    reset()
    const check = checkAddress(text)
    if (check.problem) { error = t(problems[check.problem]!, { n: check.count ?? 0 }); return }
    busy = true
    try {
      found = await lookupToken(await connect(network, app.data.rpc[network.id]), network, check.address as Address)
      if (!found) error = t('tokenNone', { network: network.name })
    } catch { error = t('prepareFailed', { network: network.name }) }
    busy = false
  }
</script>

{#if scanning}<Scanner onaddress={(a) => { text = a; scanning = false; void find() }} onclose={() => (scanning = false)} />{/if}
<Bar title={t('addToken')} />
<main class="page">
  <form class="stack" onsubmit={find}>
    <div><label class="label" for="net">{t('network')}</label><div class="field"><select id="net" bind:value={networkId} onchange={reset}>{#each app.networks as n (n.id)}<option value={n.id}>{n.name}</option>{/each}</select><Icon name="down" size={20} /></div></div>
    <div><label class="label" for="contract">{t('contract')}</label>
      <div class={['field', { bad: error }]}><input id="contract" class="mono" bind:value={text} oninput={reset} placeholder="0x…" autocomplete="off" autocapitalize="off" spellcheck="false" /><button type="button" class="icon" aria-label={t('scan')} onclick={() => (scanning = true)}><Icon name="scan" /></button></div>
      {#if error}<p class="hint bad" role="alert">{error}</p>{/if}</div>
    {#if !found}<button class="btn" disabled={busy || !text.trim()}>{busy ? t('working') : t('tokenFind')}</button>{/if}
  </form>
  {#if found}
    <section class="card stack tight"><div class="row"><Coin symbol={found.token.symbol} size={44} /><div><h2>{found.token.name}</h2><p class="muted small">{t('tokenDecimals', { symbol: found.token.symbol, n: found.token.decimals })}</p></div></div><FullAddress address={found.token.address} /></section>
    {#if exists}<Note icon="check">{t('tokenKnown')}</Note>
    {:else}
      <Note bad>{t(found.problem === 'impostor' ? 'tokenImpostor' : 'tokenWarn')}</Note>
      <button type="button" class="btn end" onclick={async () => { await app.addToken(network, found!.token); await goto('#/') }}>{t('tokenAdd', { symbol: found.token.symbol })}</button>
    {/if}
  {/if}
</main>

<style>
  h2 { font-size: 17px; }
  .end { margin-top: auto; }
</style>
