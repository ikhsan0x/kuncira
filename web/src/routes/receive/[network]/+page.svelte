<script lang="ts">
  import { page } from '$app/state'
  import { app } from '#lib/app.svelte.ts'
  import ReceiveAt from '#lib/screens/ReceiveAt.svelte'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  const at = $derived(app.receivers.find((r) => r.networks.some((n) => n.id === page.params.network)))
</script>

{#if at}<ReceiveAt {...at} />{:else}<Bar title={t('notFound')} /><main class="page"><p class="muted">{t('notFound')}</p></main>{/if}
