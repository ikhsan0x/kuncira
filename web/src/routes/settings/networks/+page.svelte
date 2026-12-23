<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Coin from '#lib/ui/Coin.svelte'
</script>

<Bar title={t('networks')} back="#/settings" />
<main class="page">
  <p class="muted">{t('networksText')}</p>
  <ul class="list">
    {#each app.available as n (n.id)}
      {@const on = app.networks.includes(n)}
      <li><label><Coin symbol={n.name} size={36} /><b class="grow">{n.name}</b><input type="checkbox" role="switch" checked={on} disabled={on && app.networks.length === 1} onchange={(e) => app.showNetwork(n, e.currentTarget.checked)} /></label></li>
    {/each}
  </ul>
</main>

<style>
  label { display: flex; align-items: center; gap: 14px; min-height: 60px; cursor: pointer; }
</style>
