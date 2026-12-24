<script lang="ts">
  import { showHidden } from '../dapp/requests'
  import { t } from '../settings.svelte'
  /** The whole text that will be signed. Bytes that are no text are shown in hex. */
  let { text, bytes = '' }: { text: string | null; bytes?: string } = $props()
</script>

<section class="stack tight">
  <h2 id="message">{t('messageLabel')}</h2>
  <!-- svelte-ignore a11y_no_noninteractive_tabindex -->
  <div class={['card message', { mono: !text }]} data-testid="message" tabindex="0" role="group" aria-labelledby="message">{text ? showHidden(text) : bytes}</div>
</section>

<style>
  h2 { font-size: 15px; font-weight: 600; color: var(--text-muted); }
  .message { max-height: 40vh; overflow-y: auto; white-space: pre-wrap; overflow-wrap: anywhere; font-size: 15px; }
</style>
