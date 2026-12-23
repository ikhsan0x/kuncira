<script lang="ts">
  import { app } from '../app.svelte'
  import { kindOf } from '../chain'
  import type { Network } from '../chain/networks'
  import type { Address } from '../chain/types'
  import { showExact } from '../amount'
  import { list, settings, t } from '../settings.svelte'
  import Bar from '../ui/Bar.svelte'
  import { copyText } from '../ui/copy'
  import FullAddress from '../ui/FullAddress.svelte'
  import Icon from '../ui/Icon.svelte'
  import KeyMark from '../ui/KeyMark.svelte'
  import Note from '../ui/Note.svelte'
  import QrCode from '../ui/QrCode.svelte'
  let { address, networks }: { address: Address; networks: Network[] } = $props()
  let copied = $state(false)
  const names = $derived(list(networks.map((n) => n.name)))
  /** A new account that the network keeps a part of. */
  const empty = $derived(networks.map((n) => app.find(n.id, 'native')).find((h) => h?.locked && h.balance === 0n))
  async function copy() { copied = await copyText(address); setTimeout(() => (copied = false), 2000) }
</script>

<Bar title={networks.length === 1 && app.receivers.length > 1 ? t('receiveOn', { network: names }) : t('receive')} />
<main class="page">
  <div class="paper"><QrCode {address} /><div class="row"><KeyMark address={app.address} /><b>{app.accountName}</b></div><FullAddress {address} /></div>
  <div class={{ two: 'share' in navigator }}>
    <button type="button" class="btn" onclick={copy}><Icon name={copied ? 'check' : 'copy'} size={20} width={2} /><span aria-live="polite">{t(copied ? 'copied' : 'copy')}</span></button>
    {#if 'share' in navigator}<button type="button" class="btn line" onclick={() => navigator.share({ text: address }).catch(() => {})}><Icon name="share" size={20} width={2} />{t('share')}</button>{/if}
  </div>
  {#if kindOf(networks[0]!).receive}<Note icon="check">{t('newAddress')}</Note>{/if}
  {#if empty}<Note>{t('firstDeposit', { network: empty.network.name, amount: showExact(empty.locked!, empty.decimals, settings.separators), symbol: empty.symbol })}</Note>{/if}
  <section><h2>{t(networks.length > 1 ? 'oneAddress' : 'onlyNetwork', { networks: names })}</h2><p class="muted">{t(networks.length > 1 ? 'oneAddressText' : 'onlyNetworkText', { networks: names })}</p></section>
</main>

<style>
  .paper { display: flex; flex-direction: column; align-items: center; gap: 22px; padding: 26px 12px 24px; border-radius: var(--radius-panel); background: #fff; color: #14211c; --key: #c79a3b; }
  h2 { margin-bottom: 6px; font-size: 16px; }
  section { font-size: 15px; }
  @media (min-width: 900px) { .paper { border: 1px solid var(--divider); } }
</style>
