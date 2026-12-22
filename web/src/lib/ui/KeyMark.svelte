<script lang="ts">
  import { keyBlade } from '../account-key'
  let { address, width = 52, label }: { address: string; width?: number; label?: string } = $props()
</script>

<svg role={label ? 'img' : undefined} aria-label={label} aria-hidden={label ? undefined : 'true'} {width} height={Math.round((width * 37) / 119)} viewBox="0 0 119 37">
  <path fill-rule="evenodd" d="M18.5 0.5a18 18 0 100 36a18 18 0 000-36zM11.500 13.500a5 5 0 110 10a5 5 0 010-10z" />
  <path d={keyBlade(address)} />
</svg>

<style>
  path { fill: var(--key); }
</style>
