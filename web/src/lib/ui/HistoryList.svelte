<script lang="ts">
  import { shortAddress } from '../address'
  import { showAmount } from '../amount'
  import { networkById } from '../chain/networks'
  import type { HistoryItem } from '../chain/history'
  import { settings, showDate, t } from '../settings.svelte'
  import Icon from './Icon.svelte'
  let { items }: { items: HistoryItem[] } = $props()
  const title = (i: HistoryItem) => i.status === 'failed' ? t('failed') : i.status === 'pending' ? t('pending') : t(i.direction === 'in' ? 'received' : i.direction === 'self' ? 'selfSent' : 'sent')
</script>

<ul class="list">
  {#each items as i (`${i.networkId} ${i.hash} ${i.asset} ${i.direction}`)}
    <li>
      <a class="item" href="#/tx/{i.networkId}/{i.hash}">
        <span class={['lead', { 'bad-text': i.status === 'failed' }]}><Icon name={i.status === 'failed' ? 'x' : i.status === 'pending' ? 'clock' : i.direction === 'in' ? 'recv' : 'send'} width={2} /></span>
        <span class="grow"><b class={{ 'bad-text': i.status === 'failed' }}>{title(i)}</b><small>{t(i.direction === 'in' ? 'fromAddress' : 'toAddress', { address: shortAddress(i.other) })}, {networkById(i.networkId)?.name}</small></span>
        <span class="end"><b class="nowrap">{i.direction === 'in' ? '+' : '−'}{showAmount(BigInt(i.amount), i.decimals, settings.separators, 4)} {i.symbol}</b><small>{showDate(i.time)}</small></span>
      </a>
    </li>
  {:else}<li class="muted none">{t('noHistory')}</li>{/each}
</ul>

<style>
  .lead { color: var(--link); }
  .lead.bad-text { color: var(--danger); }
  .none { padding: 18px 0; border: 0 !important; }
</style>
