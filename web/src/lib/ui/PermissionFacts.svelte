<script lang="ts">
  import { shortAddress } from '../chain'
  import { t } from '../settings.svelte'
  import FullAddress from './FullAddress.svelte'
  import { type Given, howLongOf, usableOf, whatOf } from './permission'
  /** Who may take what, for how long. */
  let { permission: p, unknown = false }: { permission: Given; unknown?: boolean } = $props()
</script>

<section class="card stack tight" data-testid="permission">
  <h2>{t('permTitle')}</h2>
  <p class="what" data-testid="permission-what">{whatOf(p)}</p>
  {#if unknown}<p class="muted small">{t('tokenStranger', { address: shortAddress(p.asset) })}</p>{/if}
  <h2>{t('permBy')}</h2>
  <FullAddress address={p.spender} />
  <p class="muted small">{[howLongOf(p), p.usable && usableOf(p.usable)].filter(Boolean).join(' ')}</p>
</section>

<style>
  h2 { font-size: 15px; font-weight: 600; color: var(--text-muted); }
  .what { font-size: 22px; line-height: 1.25; font-weight: 700; letter-spacing: -0.02em; overflow-wrap: anywhere; }
</style>
