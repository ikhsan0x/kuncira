<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { NETWORKS } from '#lib/chain/networks.ts'
  import { list, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import { copyText } from '#lib/ui/copy.ts'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import KeyMark from '#lib/ui/KeyMark.svelte'
  import QrCode from '#lib/ui/QrCode.svelte'
  let copied = $state(false)
  const names = list(NETWORKS.filter((n) => !n.testnet).map((n) => n.name))
  async function copy() { copied = await copyText(app.address); setTimeout(() => (copied = false), 2000) }
</script>

<Bar title={t('receive')} />
<main class="page">
  <div class="paper"><QrCode address={app.address} /><div class="row"><KeyMark address={app.address} /><b>{app.accountName}</b></div><FullAddress address={app.address} /></div>
  <div class={{ two: 'share' in navigator }}>
    <button type="button" class="btn" onclick={copy}><Icon name={copied ? 'check' : 'copy'} size={20} width={2} /><span aria-live="polite">{t(copied ? 'copied' : 'copy')}</span></button>
    {#if 'share' in navigator}<button type="button" class="btn line" onclick={() => navigator.share({ text: app.address }).catch(() => {})}><Icon name="share" size={20} width={2} />{t('share')}</button>{/if}
  </div>
  <section><h2>{t('oneAddress')}</h2><p class="muted">{t('oneAddressText', { networks: names })}</p></section>
</main>

<style>
  .paper { display: flex; flex-direction: column; align-items: center; gap: 22px; padding: 26px 12px 24px; border-radius: var(--radius-panel); background: #fff; color: #14211c; --key: #c79a3b; }
  h2 { margin-bottom: 6px; font-size: 16px; }
  section { font-size: 15px; }
  @media (min-width: 900px) { .paper { border: 1px solid var(--divider); } }
</style>
