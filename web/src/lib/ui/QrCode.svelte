<script lang="ts">
  import { shortAddress } from '../address'
  import { t } from '../settings.svelte'
  import { qrRows } from './qr'
  let { address }: { address: string } = $props()
  const rows = $derived(qrRows(address))
  const d = $derived(rows.flatMap((row, y) => row.map((on, x) => (on ? `M${x} ${y}h1v1h-1z` : ''))).join(''))
</script>

<svg role="img" aria-label={t('qrLabel', { address: shortAddress(address) })} viewBox="0 0 {rows.length} {rows.length}" shape-rendering="crispEdges"><path {d} /></svg>

<style>
  svg { width: 232px; height: 232px; }
  path { fill: #0a3a2d; }
</style>
