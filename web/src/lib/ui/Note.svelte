<script lang="ts">
  import type { Snippet } from 'svelte'
  import Icon from './Icon.svelte'
  import type { IconName } from './icons'
  let { bad = false, icon = 'alert', children }: { bad?: boolean; icon?: IconName; children: Snippet } = $props()
</script>

<div class={['note', { bad }]} role={bad ? 'alert' : undefined}><Icon name={icon} size={20} /><div class="grow">{@render children()}</div></div>
