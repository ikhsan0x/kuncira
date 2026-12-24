<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { apps } from '#lib/dapp/apps.svelte.ts'
  import { hostOf } from '#lib/dapp/requests.ts'
  import { showDate, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Icon from '#lib/ui/Icon.svelte'
</script>

<Bar title={t('apps')} />
<main class="page">
  {#if app.data.apps.length}
    <p class="muted small">{t('appsText')}</p>
    <ul class="stack tight">
      {#each app.data.apps as a (a.id)}
        <li class="card">
          <b>{a.name}</b><p class="muted small">{hostOf(a.url) ?? t('offerNoSite')}</p>
          <div class="row between"><span class="small">{t('appUntil', { account: app.data.accounts[a.account]?.name ?? '', date: showDate(a.expires) })}</span><button type="button" class="link danger" aria-label={t('disconnectApp', { app: a.name })} onclick={() => apps.disconnect(a.id)}>{t('disconnect')}</button></div>
        </li>
      {/each}
    </ul>
  {:else}<div class="stack tight"><h2>{t('appsNone')}</h2><p class="muted">{t('appsNoneText')}</p></div>{/if}
  <a class="item permissions" href="#/apps/permissions"><span class="grow"><b>{t('permissions')}</b></span><Icon name="next" size={20} /></a>
  <a class="btn end" href="#/apps/connect"><Icon name="link" size={20} width={2} />{t('connectApp')}</a>
</main>

<style>
  .card { padding: 14px 18px 6px; }
  .end { margin-top: auto; }
</style>
