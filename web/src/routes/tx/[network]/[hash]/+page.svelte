<script lang="ts">
  import { page } from '$app/state'
  import { app, nameOf } from '#lib/app.svelte.ts'
  import { showExact } from '#lib/amount.ts'
  import { kindOf } from '#lib/chain/index.ts'
  import { networkById, transactionUrl } from '#lib/chain/networks.ts'
  import { settings, showDateTime, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import BandEdge from '#lib/ui/BandEdge.svelte'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  const network = $derived(networkById(page.params.network ?? ''))
  const item = $derived(app.history.find((i) => i.networkId === network?.id && i.hash === page.params.hash))
  const bad = $derived(item?.status === 'failed')
  const amount = $derived(item ? showExact(BigInt(item.amount), item.decimals, settings.separators) : '')
  const values = $derived({ amount, symbol: item?.symbol ?? '', network: network?.name ?? '' })
</script>

{#if item && network}
  <section class={['top', { band: !bad }]} aria-live="polite">
    <span class="mark"><Icon name={bad ? 'x' : item.status === 'pending' ? 'refresh' : 'check'} size={60} width={2.4} spin={item.status === 'pending'} /></span>
    <h1>{t(bad ? 'txFailed' : item.status === 'pending' ? 'txPending' : item.direction === 'in' ? 'txReceived' : 'txSent', values)}</h1>
    <p>{t(bad ? item.fee === '0' ? 'txFailedFree' : 'txFailedText' : item.status === 'pending' ? 'txPendingText' : 'txSentText', values)}</p>
  </section>
  {#if !bad}<BandEdge address={item.other} />{/if}
  <main class="page">
    <dl class="facts">
      <div><dt>{t(item.direction === 'in' ? 'from' : 'to')}</dt><dd>{nameOf(item.other)}</dd></div>
      <div><dt>{t('network')}</dt><dd>{network.name}</dd></div>
      {#if item.memo}<div><dt>{t(kindOf(network).tag ? 'tag' : 'memo')}</dt><dd class="mono">{item.memo}</dd></div>{/if}
      <div><dt>{t('time')}</dt><dd>{showDateTime(item.time)}</dd></div>
      {#if item.fee}<div><dt>{t('fee')}</dt><dd>{showExact(BigInt(item.fee), network.native.decimals, settings.separators)} {network.native.symbol}</dd></div>{/if}
      <div><dt>{t('txHash')}</dt><dd class="mono" title={item.hash}>{item.hash.slice(0, 6)}…{item.hash.slice(-4)}</dd></div>
    </dl>
    <div class="card"><FullAddress address={item.other} /></div>
    <div class="bottom stack tight"><a class="btn" href="#/">{t('toWallet')}</a><a class="btn plain" href={transactionUrl(network, item.hash)} target="_blank" rel="noreferrer noopener"><Icon name="ext" size={20} width={2} />{t('seeExplorer')}</a></div>
  </main>
{:else}<Bar title={t('notFound')} /><main class="page"></main>{/if}

<style>
  .top { display: flex; flex-direction: column; gap: 10px; padding: 56px 24px 28px; }
  .top:not(.band) p { color: var(--text-muted); }
  h1 { font-size: clamp(24px, 8vw, 32px); overflow-wrap: anywhere; }
  .mark { color: var(--key); margin-left: -8px; }
  .top:not(.band) .mark { color: var(--danger); }
  .band p { color: var(--on-band-muted); }
  @media (min-width: 900px) { .top { padding: 56px 40px 28px; } }
</style>
