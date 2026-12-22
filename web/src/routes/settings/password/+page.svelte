<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import NewPassword from '#lib/ui/NewPassword.svelte'
  import Note from '#lib/ui/Note.svelte'
  import PasswordField from '#lib/ui/PasswordField.svelte'
  let current = $state('')
  let next = $state('')
  let ready = $state(false)
  let busy = $state(false)
  let wrong = $state(false)
  let done = $state(false)
  async function change(e: SubmitEvent) {
    e.preventDefault()
    if (!ready || busy) return
    busy = true
    wrong = false
    try { await app.changePassword(current, next); done = true } catch { wrong = true }
    current = ''
    busy = false
  }
</script>

<Bar title={t('changePass')} back="#/settings" />
<main class="page">
  {#if done}<Note icon="check">{t('passChanged')}</Note><a class="btn" href="#/settings">{t('done')}</a>
  {:else}
    <form class="stack" onsubmit={change}>
      <div><PasswordField label={t('currentPass')} bind:value={current} bad={wrong} />{#if wrong}<p class="hint bad" role="alert">{t('unlockWrong')}</p>{/if}</div>
      <NewPassword label={t('newPass')} bind:value={next} bind:ready />
      <button class="btn" disabled={!current || !ready || busy}>{busy ? t('working') : t('changePass')}</button>
    </form>
  {/if}
</main>
