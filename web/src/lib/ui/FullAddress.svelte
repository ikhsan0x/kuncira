<script lang="ts">
  import { addressGroups } from '../address'
  let { address, large = false }: { address: string; large?: boolean } = $props()
  const groups = $derived(addressGroups(address))
</script>

<!-- Selecting and copying the groups gives the address without spaces. -->
<div class={['address mono', { large }]} data-address={address}>{#each groups as group, i (i)}<span class={{ edge: i === 0 || i === groups.length - 1 }}>{group}</span>{/each}</div>

<style>
  .address { display: grid; grid-template-columns: repeat(5, max-content); gap: 6px clamp(7px, 3vw, 12px); font-size: 15px; line-height: 1.35; }
  .large { font-size: clamp(15px, 4.6vw, 18px); }
  .edge { font-weight: 600; }
</style>
