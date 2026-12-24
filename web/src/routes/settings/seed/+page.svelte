<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { passkeyMessage } from '#lib/passkey-message.ts'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import Note from '#lib/ui/Note.svelte'
  import PasswordField from '#lib/ui/PasswordField.svelte'
  import SeedGrid from '#lib/ui/SeedGrid.svelte'
  import WordQuiz from '#lib/ui/WordQuiz.svelte'
  let password = $state('')
  let phrase = $state('')
  let wrong = $state('')
  let busy = $state(false)
  let testing = $state(false)
  let written = $state(false)
  // Writing twelve words down takes longer than looking at them.
  const minutes = app.data.paper ? 1 : 5
  $effect(() => {
    if (!phrase) return
    const hide = () => { phrase = ''; testing = false }
    const timer = setTimeout(hide, minutes * 60_000)
    const onhide = () => { if (document.hidden) hide() }
    document.addEventListener('visibilitychange', onhide)
    return () => { clearTimeout(timer); document.removeEventListener('visibilitychange', onhide) }
  })
  async function reveal(e: SubmitEvent) {
    e.preventDefault()
    busy = true
    wrong = ''
    try { phrase = await app.reveal(password) } catch { wrong = t('unlockWrong') }
    password = ''
    busy = false
  }
  async function touch() {
    busy = true
    wrong = ''
    try { phrase = (await app.revealWithPasskey()) ?? ''; if (!phrase) wrong = t('pkNothing') } catch (e) { wrong = passkeyMessage(e) }
    busy = false
  }
  async function pass() { phrase = ''; testing = false; await app.wroteDown(); written = true }
</script>

<Bar title={t('seedPhrase')} back="#/settings" />
<main class="page">
  {#if phrase && testing}<WordQuiz {phrase} onpass={pass} onback={() => (testing = false)} />
  {:else if phrase}
    {#if !app.data.paper}<div class="stack tight"><h1>{t('seedTitle', { n: 12 })}</h1></div>{/if}
    <SeedGrid {phrase} /><Note bad>{t('seedWarn')}</Note><p class="small muted">{t('revealTimer', { n: minutes })}</p>
    <div class="end stack tight">
      {#if !app.data.paper}<button type="button" class="btn" onclick={() => (testing = true)}>{t('seedDone')}</button>{/if}
      <button type="button" class={['btn', { plain: !app.data.paper }]} onclick={() => (phrase = '')}>{t('revealHide')}</button>
    </div>
  {:else if app.passkey}
    {#if written}<Note icon="check">{t('paperDone')}</Note>{/if}
    <p class="muted">{t('pkReveal')}</p>
    {#if wrong}<Note bad>{wrong}</Note>{/if}
    <button type="button" class="btn" disabled={busy} onclick={touch}><Icon name="finger" size={22} />{busy ? t('working') : t('reveal')}</button>
  {:else}
    <p class="muted">{t('revealText')}</p>
    <form class="stack" onsubmit={reveal}><div><PasswordField label={t('password')} bind:value={password} bad={!!wrong} />{#if wrong}<p class="hint bad" role="alert">{wrong}</p>{/if}</div><button class="btn" disabled={!password || busy}>{busy ? t('working') : t('reveal')}</button></form>
  {/if}
</main>

<style>
  .end { margin-top: auto; }
</style>
