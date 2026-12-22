<script lang="ts">
  let { phrase }: { phrase: string } = $props()
  const words = $derived(phrase.split(' '))
</script>

<ol class={{ long: words.length > 12 }}>{#each words as word, i (i)}<li><span aria-hidden="true">{i + 1}</span><b>{word}</b></li>{/each}</ol>

<style>
  ol { columns: 2; column-gap: 28px; padding: 12px 18px 16px; border-radius: var(--radius-card); background: var(--backup-tint); }
  li { display: flex; align-items: baseline; gap: 10px; min-height: 40px; padding: 8px 0; border-bottom: 1px solid color-mix(in srgb, var(--key) 35%, transparent); break-inside: avoid; }
  span { width: 22px; text-align: right; font-size: 14px; color: var(--backup-text); user-select: none; }
  b { font-size: 17px; }
  .long li { min-height: 34px; padding: 5px 0; }
</style>
