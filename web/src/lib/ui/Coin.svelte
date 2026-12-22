<script lang="ts">
  let { symbol, size = 40 }: { symbol: string; size?: 36 | 40 | 44 } = $props()
</script>

<span class={['coin', { s36: size === 36, s44: size === 44 }]} aria-hidden="true">{[...symbol][0]}</span>

<style>
  .coin { display: grid; place-items: center; flex: none; width: 40px; height: 40px; border-radius: 50%; background: var(--accent-tint); color: var(--link); font-size: 14px; font-weight: 800; }
  .s36 { width: 36px; height: 36px; }
  .s44 { width: 44px; height: 44px; }
</style>
