<script lang="ts">
  import { amountOf, app, valueOf } from '#lib/app.svelte.ts'
  import { shortAddress } from '#lib/chain/index.ts'
  import type { Holding } from '#lib/chain/types.ts'
  import { showCents } from '#lib/amount.ts'
  import { dollars, list, settings, showTime, t } from '#lib/settings.svelte.ts'
  import BandEdge from '#lib/ui/BandEdge.svelte'
  import Coin from '#lib/ui/Coin.svelte'
  import HistoryList from '#lib/ui/HistoryList.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import KeyMark from '#lib/ui/KeyMark.svelte'
  import Note from '#lib/ui/Note.svelte'
  const worth = (h: Holding) => { const value = valueOf(h); return value ? dollars(value) : t('noPrice') }
  const empty = $derived(app.complete && app.visible.length === 0 && app.online)
  const known = $derived(Object.keys(app.readings).length > 0 && Number.isFinite(app.oldest))
  const stale = $derived(known && (!app.online || app.failing.length > 0))
  const canSend = $derived(app.online && app.holdings.some((h) => h.balance > 0n))
</script>

<svelte:head><title>{t('wallet')} · Kuncira</title></svelte:head>
<section class="band">
  <div class="band-in">
    <div class="row between">
      <a class="account row" href="#/accounts" aria-label={t('switchAccount', { name: app.accountName })}>
        <KeyMark address={app.address} />
        <span><b>{app.accountName}</b><small class="mono muted">{shortAddress(app.address)}</small></span><Icon name="down" size={18} width={2} />
      </a>
      <a class="icon phone apps" href="#/apps" aria-label={t('apps')}><Icon name="link" /></a>
      <button type="button" class="icon phone" aria-label={t('lockNow')} onclick={() => app.lock()}><Icon name="lock" /></button>
    </div>
    <div class="money">
      <div>
        <h1>{t('total')}</h1>
        <p class="total" aria-live="polite" aria-busy={app.loading}>{#if known}<span>{dollars('')}</span>{showCents(app.totalCents, settings.separators)}{:else}<span>{t('loading')}</span>{/if}</p>
        {#if stale}<p class="muted small">{t('asOf', { time: showTime(app.oldest) })}</p>{:else if known && app.unpriced}<p class="muted small">{t('unpriced')}</p>{/if}
      </div>
      <div class="two actions">
        {#if canSend}<a class="btn band" href="#/send"><Icon name="send" size={20} width={2} />{t('send')}</a>
        {:else}<button type="button" class="btn band" disabled><Icon name="send" size={20} width={2} />{t('send')}</button>{/if}
        <a class="btn band-line" href="#/receive"><Icon name="recv" size={20} width={2} />{t('receive')}</a>
      </div>
    </div>
  </div>
</section>
<BandEdge address={app.address} />

<main class="page roomy">
  {#if !app.online}<Note icon="off">{t(known ? 'offline' : 'offlineEmpty')}</Note>
  {:else if app.failing.length}
    <Note bad>{t('rpcFailed', { networks: list(app.failing.map((n) => n.name)) })}
      <div class="row"><button type="button" class="link" onclick={() => app.refresh()}>{t('retry')}</button><a class="link" href="#/settings/rpc">{t('changeServer')}</a></div></Note>
  {/if}
  {#if !app.data.paper}
    <Note icon="lock" bad={app.data.cloud !== 'cloud'}>{t(app.data.cloud === 'cloud' ? 'paperMissing' : 'paperWaiting')}<div class="row"><a class="link" href="#/settings/seed">{t('paperGo')}</a></div></Note>
  {/if}
  {#if empty}
    <div class="stack nothing"><h2>{t('emptyTitle')}</h2><p class="muted">{t('emptyText')}</p>
      <a class="btn" href="#/receive"><Icon name="recv" size={20} width={2} />{t('emptyGo')}</a>{#if app.tokenNetworks.length}<a class="btn line" href="#/add-token"><Icon name="plus" size={20} width={2} />{t('addToken')}</a>{/if}</div>
  {:else}
    <div class="columns">
      <section>
        <div class="row between"><h2>{t('assets')}</h2>{#if app.tokenNetworks.length}<a class="link" href="#/add-token"><Icon name="plus" size={18} width={2} />{t('addToken')}</a>{/if}</div>
        <ul class="list">
          {#each app.visible as h (`${h.network.id} ${h.asset}`)}
            <li><a class="item" href="#/token/{h.network.id}/{h.asset}"><Coin symbol={h.symbol} /><span class="grow"><b>{h.name}</b><small>{h.network.name}</small></span><span class="end"><b class="nowrap">{amountOf(h)} {h.symbol}</b><small>{worth(h)}</small></span></a></li>
          {/each}
        </ul>
      </section>
      <section class="recent"><div class="row between"><h2>{t('recent')}</h2></div><HistoryList items={app.history.slice(0, 4)} /><a class="link" href="#/history">{t('seeAll')}</a></section>
    </div>
  {/if}
</main>

<style>
  h1 { font-size: 15px; font-weight: 500; letter-spacing: 0; color: var(--on-band-muted); }
  .account { min-height: 44px; color: inherit; text-decoration: none; line-height: 1.25; }
  .account b, .account small { display: block; }
  .account small { font-size: 13px; }
  .phone { margin-right: -10px; }
  .apps { margin: 0 -8px 0 auto; }
  .money { display: flex; flex-direction: column; gap: 26px; }
  .total { margin-top: 4px; font-size: clamp(34px, 11.5vw, 46px); line-height: 1.1; font-weight: 700; letter-spacing: -0.03em; }
  .total span { font-size: 22px; font-weight: 600; letter-spacing: 0; color: var(--on-band-muted); }
  .page { padding-top: 10px; }
  .recent { display: none; }
  .nothing { gap: 12px; margin: auto 0; padding: 20px 4px; max-width: 460px; }
  .nothing h2 { font-size: 24px; }
  section > .row { min-height: 44px; }
  @media (min-width: 900px) {
    .phone { display: none; }
    .money { flex-direction: row; align-items: flex-end; justify-content: space-between; }
    .total { font-size: 56px; }
    .total span { font-size: 26px; }
    .actions { width: 290px; }
    .columns { display: grid; grid-template-columns: repeat(auto-fit, minmax(340px, 1fr)); gap: 32px 56px; }
    .recent { display: block; }
  }
</style>
