<script lang="ts">
  import { bandEdge, EDGE } from '../account-key'
  let { address }: { address: string } = $props()
  const id = $props.id()
  let width = $state(390)
</script>

<div bind:clientWidth={width} aria-hidden="true">
  <svg {id} width="100%" height={EDGE.height} viewBox="0 0 {width} {EDGE.height}" preserveAspectRatio="xMinYMin slice"><path d={bandEdge(address, Math.ceil(width / EDGE.unit) + 1)} /></svg>
</div>

<style>
  svg { margin-top: -1px; }
  path { fill: var(--band); }
</style>
