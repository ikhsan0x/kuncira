<script lang="ts">
  import { type IconName, ICONS } from './icons'
  let { name, size = 22, width = 1.8, spin = false }: { name: IconName; size?: number; width?: number; spin?: boolean } = $props()
</script>

<svg aria-hidden="true" class={{ spin }} width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width={width} stroke-linecap="round" stroke-linejoin="round"><path d={ICONS[name]} /></svg>
