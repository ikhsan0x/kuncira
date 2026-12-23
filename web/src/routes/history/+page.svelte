<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { list, t } from '#lib/settings.svelte.ts'
  import HistoryList from '#lib/ui/HistoryList.svelte'
  import Note from '#lib/ui/Note.svelte'
  const problems = $derived(app.fetched.problems)
  const evm = $derived(app.networks.filter((n) => n.family === 'evm'))
  const recent = $derived(app.networks.filter((n) => n.shortHistory))
  const other = $derived(evm.length < app.networks.length)
</script>

<svelte:head><title>{t('history')} · Kuncira</title></svelte:head>
<main class="page">
  <div class="row between"><h1>{t('history')}</h1>{#if app.data.etherscanKey || other}<button type="button" class="link" disabled={app.loadingHistory} onclick={() => app.refreshHistory()}>{app.loadingHistory ? t('working') : t('refresh')}</button>{/if}</div>
  {#if problems.key}<Note bad>{t('historyKey')} <a class="link" href="#/settings/history">{t('fullHistory')}</a></Note>{/if}
  {#if problems.limit}<Note bad>{t('historyLimit')}</Note>{/if}
  {#if problems.offline}<Note bad>{t('historyOffline', { networks: list(problems.offline) })}</Note>{/if}
  <HistoryList items={app.history} />
  {#if problems.plan}<p class="small muted">{t('historyMissing', { networks: list(problems.plan) })}</p>{/if}
  {#if recent.length}<p class="small muted">{t('historyRecent', { networks: list(recent.map((n) => n.name)) })}</p>{/if}
  {#if app.fetched.hidden}<p class="small muted">{t('historyHidden', { n: app.fetched.hidden })}</p>{/if}
  {#if !app.data.etherscanKey && evm.length}
    <section class="stack tight local"><h2>{t('historyLocal')}</h2><p>{t('historyLocalText', { networks: list(evm.map((n) => n.name)) })}</p><a class="btn line" href="#/settings/history">{t('historyOn')}</a></section>
  {/if}
</main>

<style>
  .local { padding: 18px; border-radius: var(--radius-card); background: var(--accent-tint); font-size: 15px; }
  .local h2 { font-size: 17px; }
</style>
