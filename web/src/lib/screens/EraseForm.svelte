<script lang="ts">
  import { app } from '../app.svelte'
  import { t } from '../settings.svelte'
  let typed = $state('')
  const ok = $derived(typed.trim().toUpperCase() === t('eraseWord'))
</script>

<form class="stack" onsubmit={(e) => { e.preventDefault(); if (ok) void app.erase() }}>
  <div class="stack tight"><h2>{t('eraseTitle')}</h2><p class="muted">{t(app.passkey ? 'pkEraseText' : 'eraseText')}</p></div>
  <div><label class="label" for="erase">{t('eraseAsk', { word: t('eraseWord') })}</label><div class="field"><input id="erase" bind:value={typed} autocomplete="off" autocapitalize="characters" spellcheck="false" /></div></div>
  <button class="btn danger" disabled={!ok}>{t('eraseGo')}</button>
</form>
