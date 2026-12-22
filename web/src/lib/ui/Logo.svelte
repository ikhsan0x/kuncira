<script lang="ts">
  import { LOGO } from './logo'
  let { height = 24, band = false }: { height?: number; band?: boolean } = $props()
  // The drawing has a margin of 4 around it, which is cut off here.
  const width = LOGO.width - 8
</script>

<svg class={{ band }} role="img" aria-label="Kuncira" {height} width={Math.round((height * width) / 56)} viewBox={`4 4 ${width} 56`}><path class="symbol" d={LOGO.symbol} /><path d={LOGO.letters} /></svg>

<style>
  svg { display: block; flex: none; max-width: 100%; }
  path { fill: var(--text); }
  .symbol { fill: var(--band); }
  :global(:root[data-theme='dark']) .symbol, .band .symbol { fill: var(--key); }
  .band path:not(.symbol) { fill: var(--on-band); }
</style>
