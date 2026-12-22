<script lang="ts">
  import { t } from '../settings.svelte'
  import Icon from './Icon.svelte'
  let { title, back = '#/', onback }: { title: string; back?: string; onback?: () => void } = $props()
</script>

<svelte:head><title>{title} · Kuncira</title></svelte:head>
<header class="bar">
  {#if onback}<button type="button" class="icon" aria-label={t('back')} onclick={onback}><Icon name="back" /></button>
  {:else}<a class="icon ink" href={back} aria-label={t('back')}><Icon name="back" /></a>{/if}
  <h1>{title}</h1>
</header>

<style>
  .ink { color: inherit; }
</style>
