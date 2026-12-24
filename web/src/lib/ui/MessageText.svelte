<script lang="ts">
  import { showHidden } from '../dapp/requests'
  import { t } from '../settings.svelte'
  /** The whole text that will be signed. Bytes that are no text are shown in hex. */
  let { text, bytes = '', label = t('messageLabel'), code = false, bare = false }: { text: string | null; bytes?: string; label?: string; code?: boolean; /** Without the heading, where something else says it already. */ bare?: boolean } = $props()
</script>

<section class="stack tight">
  {#if !bare}<h2>{label}</h2>{/if}
  <!-- svelte-ignore a11y_no_noninteractive_tabindex -->
  <div class={['card message', { mono: !text || code }]} data-testid="message" tabindex="0" role="group" aria-label={label}>{text ? showHidden(text) : bytes}</div>
</section>

<style>
  h2 { font-size: 15px; font-weight: 600; color: var(--text-muted); }
  .message { max-height: 40vh; overflow-y: auto; white-space: pre-wrap; overflow-wrap: anywhere; font-size: 15px; }
  .message.mono { font-size: 13px; }
</style>
