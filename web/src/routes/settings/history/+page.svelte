<script lang="ts">
  import { goto } from '$app/navigation'
  import { app } from '#lib/app.svelte.ts'
  import { NETWORKS } from '#lib/chain/networks.ts'
  import { list, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  let key = $state(app.data.etherscanKey)
  const names = (free: boolean) => list(NETWORKS.filter((n) => n.family === 'evm' && n.family === 'evm' && !n.testnet && n.etherscanFree === free).map((n) => n.name))
</script>

<Bar title={t('fullHistory')} back="#/settings" />
<main class="page">
  <p>{t('keyText')}</p>
  <ul class="stack tight">
    <li class="row"><Icon name="check" size={20} width={2.2} /><span class="grow">{t('keyFree', { networks: names(true) })}</span></li>
    <li class="row muted"><Icon name="x" size={20} width={2.2} /><span class="grow">{t('keyPaid', { networks: names(false) })}</span></li>
  </ul>
  <a class="link" href="https://etherscan.io/apidashboard" target="_blank" rel="noreferrer noopener"><Icon name="ext" size={18} width={2} />{t('keyGet')}</a>
  <form class="stack" onsubmit={async (e) => { e.preventDefault(); await app.setEtherscanKey(key); await goto('#/history') }}>
    <div><label class="label" for="key">{t('keyLabel')}</label><div class="field"><input id="key" class="mono" bind:value={key} autocomplete="off" autocapitalize="off" spellcheck="false" /></div></div>
    <button class="btn" disabled={!/^\w{20,64}$/.test(key.trim())}>{t('keyOn')}</button>
    {#if app.data.etherscanKey}<button type="button" class="btn plain" onclick={async () => { await app.setEtherscanKey(''); key = '' }}>{t('keyOff')}</button>{/if}
  </form>
</main>
