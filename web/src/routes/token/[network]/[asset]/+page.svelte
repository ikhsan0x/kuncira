<script lang="ts">
  import { goto } from '$app/navigation'
  import { page } from '$app/state'
  import { app, valueOf } from '#lib/app.svelte.ts'
  import { showCents, showExact } from '#lib/amount.ts'
  import { kindOf } from '#lib/chain/index.ts'
  import { addressUrl } from '#lib/chain/networks.ts'
  import { dollars, settings, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import HistoryList from '#lib/ui/HistoryList.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  const h = $derived(app.find(page.params.network ?? '', page.params.asset ?? ''))
  const items = $derived(h ? app.history.filter((i) => i.networkId === h.network.id && i.asset.toLowerCase() === h.asset.toLowerCase()) : [])
  const value = $derived(h ? valueOf(h) : null)
</script>

{#if h}
  <Bar title={t('onNetwork', { asset: h.name, network: h.network.name })} />
  <main class="page">
    <div><p class="big">{showExact(h.balance, h.decimals, settings.separators)} <span>{h.symbol}</span></p>
      <p class="muted">{value && h.price ? `${t('about', { value: dollars(value) })}, ${t('perUnit', { price: dollars(showCents(h.price / 1000000n, settings.separators)), symbol: h.symbol })}` : t('noPrice')}</p>
      {#if h.locked && h.balance > 0n}<p class="muted">{t('locked', { network: h.network.name, amount: showExact(h.locked, h.decimals, settings.separators), symbol: h.symbol })}</p>{/if}</div>
    <div class="two">
      {#if h.balance > 0n && app.online}<a class="btn" href="#/send?{h.network.id}/{h.asset}"><Icon name="send" size={20} width={2} />{t('send')}</a>{:else}<button type="button" class="btn" disabled>{t('send')}</button>{/if}
      <a class="btn line" href="#/receive/{h.network.id}"><Icon name="recv" size={20} width={2} />{t('receive')}</a>
    </div>
    {#if h.asset !== 'native'}<div class="card stack tight"><h3>{t('contract')}</h3><FullAddress address={h.asset} /></div>{/if}
    <section><h2>{t('history')}</h2><HistoryList {items} />{#if h.network.family === 'evm' && !app.data.etherscanKey}<a class="link" href="#/settings/history">{t('historyOn')}</a>{/if}</section>
    <div class="bottom stack tight">
      <!-- One of many addresses would only show a part of the account. -->
      {#if !kindOf(h.network).receive}<a class="btn plain" href={addressUrl(h.network, app.addressOn(h.network))} target="_blank" rel="noreferrer noopener"><Icon name="ext" size={20} width={2} />{t('openExplorer')}</a>{/if}
      {#if h.custom}<button type="button" class="btn plain" onclick={async () => { const { network, asset } = h; await goto('#/'); await app.removeToken(network, asset) }}>{t('removeToken')}</button>{/if}
    </div>
  </main>
{:else}<Bar title={t('notFound')} /><main class="page"><p class="muted">{t(app.loading ? 'loading' : 'notFound')}</p></main>{/if}

<style>
  .big { font-size: clamp(26px, 9vw, 38px); line-height: 1.15; font-weight: 700; letter-spacing: -0.02em; overflow-wrap: anywhere; }
  .big span { font-size: 22px; color: var(--text-muted); }
</style>
