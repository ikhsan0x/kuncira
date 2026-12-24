<script lang="ts">
  import { valueOf } from '../app.svelte'
  import { shortAddress } from '../chain'
  import type { Change, Holding } from '../chain/types'
  import { dollars, t } from '../settings.svelte'
  import Icon from './Icon.svelte'
  import Note from './Note.svelte'
  import { countOf, labelOf } from './permission'
  /** What leaves and what comes in, as the trial measured it. `holdings` have the prices. */
  let { changes, holdings }: { changes: Change[]; holdings: Holding[] } = $props()
  const size = (n: bigint) => (n < 0n ? -n : n)
  const rows = $derived([...changes].sort((a, b) => Number(a.amount > 0n) - Number(b.amount > 0n)).map((c) => {
    const holding = holdings.find((h) => h.asset === c.asset)
    const value = holding && valueOf(holding, size(c.amount))
    return { ...c, out: c.amount < 0n, value, text: c.id === undefined ? countOf(size(c.amount), c.info, c.asset) : `${size(c.amount) > 1n ? `${size(c.amount)} × ` : ''}${t('nftOf', { name: c.info.name || labelOf(c.info, c.asset), id: String(c.id) })}` }
  }))
</script>

<section class="stack tight">
  <h2 id="result">{t('resultTitle')}</h2>
  {#if rows.length}
    <ul class="card" aria-labelledby="result" data-testid="result">
      {#each rows as r (`${r.asset} ${r.id} ${r.out}`)}
        <li><span class={r.out ? 'out' : 'in'}><Icon name={r.out ? 'send' : 'recv'} size={20} width={2} /></span><b class="nowrap">{t(r.out ? 'resultOut' : 'resultIn')}</b><b class="end">{r.out ? '−' : '+'}{r.text}</b>
          {#if r.info.problem !== 'known'}<small class="muted">{t('tokenStranger', { address: shortAddress(r.asset) })}</small>{/if}{#if r.value}<small class="muted end">{t('about', { value: dollars(r.value) })}</small>{/if}</li>
      {/each}
    </ul>
    {#if rows.every((r) => r.out)}<Note>{t('resultOnlyOut')}</Note>{/if}
  {:else}<p class="card" data-testid="result">{t('resultNone')}</p>{/if}
  <p class="muted small">{t('resultNote')}</p>
</section>

<style>
  h2 { font-size: 15px; font-weight: 600; color: var(--text-muted); }
  ul.card { padding: 4px 18px; }
  /* The amount can be long, so what explains it has a line of its own. */
  li { display: grid; grid-template-columns: auto auto minmax(0, 1fr); align-items: center; gap: 2px 12px; padding: 12px 0; }
  li small { grid-column: 2 / -1; }
  li + li { border-top: 1px solid var(--divider); }
  .end { text-align: right; overflow-wrap: anywhere; }
  .out { color: var(--danger); }
  .in { color: var(--link); }
</style>
