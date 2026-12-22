<script lang="ts">
  let { title, text, action, onaction }: { title: string; text: string; action?: string; onaction?: () => void } = $props()
</script>

<svelte:head><title>Kuncira</title></svelte:head>
<main class="gate"><div class="stack"><h1>{title}</h1><p>{text}</p>{#if action}<button type="button" class="btn band" onclick={onaction}>{action}</button>{/if}</div></main>

<style>
  .gate { align-items: center; justify-content: center; padding: 24px; }
  .stack { max-width: 440px; }
</style>
