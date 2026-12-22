<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Note from '#lib/ui/Note.svelte'
  import PasswordField from '#lib/ui/PasswordField.svelte'
  import SeedGrid from '#lib/ui/SeedGrid.svelte'
  let password = $state('')
  let phrase = $state('')
  let wrong = $state(false)
  let busy = $state(false)
  $effect(() => {
    if (!phrase) return
    const hide = () => { phrase = '' }
    const timer = setTimeout(hide, 60_000)
    const onhide = () => { if (document.hidden) hide() }
    document.addEventListener('visibilitychange', onhide)
    return () => { clearTimeout(timer); document.removeEventListener('visibilitychange', onhide) }
  })
  async function reveal(e: SubmitEvent) {
    e.preventDefault()
    busy = true
    wrong = false
    try { phrase = await app.reveal(password) } catch { wrong = true }
    password = ''
    busy = false
  }
</script>

<Bar title={t('seedPhrase')} back="#/settings" />
<main class="page">
  {#if phrase}
    <SeedGrid {phrase} /><Note bad>{t('seedWarn')}</Note><p class="small muted">{t('revealTimer')}</p>
    <button type="button" class="btn end" onclick={() => (phrase = '')}>{t('revealHide')}</button>
  {:else}
    <p class="muted">{t('revealText')}</p>
    <form class="stack" onsubmit={reveal}><div><PasswordField label={t('password')} bind:value={password} bad={wrong} />{#if wrong}<p class="hint bad" role="alert">{t('unlockWrong')}</p>{/if}</div><button class="btn" disabled={!password || busy}>{busy ? t('working') : t('reveal')}</button></form>
  {/if}
</main>

<style>
  .end { margin-top: auto; }
</style>
