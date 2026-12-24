<script lang="ts">
  import { app } from '../app.svelte'
  import { settings, t } from '../settings.svelte'
  import Bar from '../ui/Bar.svelte'
  import Logo from '../ui/Logo.svelte'
  import Note from '../ui/Note.svelte'
  import PasswordField from '../ui/PasswordField.svelte'
  import { passkeyMessage } from '../passkey-message'
  import Icon from '../ui/Icon.svelte'
  import EraseForm from './EraseForm.svelte'
  let password = $state('')
  let wrong = $state('')
  let busy = $state(false)
  let forgot = $state(false)

  async function unlock(e: SubmitEvent) {
    e.preventDefault()
    if (!password || busy) return
    busy = true
    wrong = ''
    try { await app.unlock(password) } catch (e) { wrong = (e as Error).name === 'WrongPassword' ? t('unlockWrong') : (e as Error).message }
    busy = false
    if (app.status === 'open') password = ''
  }
  async function touch() {
    if (busy) return
    busy = true
    wrong = ''
    try { if (!(await app.unlockWithPasskey())) wrong = t('pkNothing') } catch (e) { wrong = passkeyMessage(e) }
    busy = false
  }
</script>

<svelte:head><title>Kuncira</title></svelte:head>
{#if forgot}
  <div class="view"><Bar title={t(app.passkey ? 'pkLost' : 'forgotTitle')} onback={() => (forgot = false)} /><main class="page"><Note bad>{t(app.passkey ? 'pkLostText' : 'forgotText')}</Note><EraseForm /></main></div>
{:else}
  <main class="gate">
    <div class="art"><Logo height={48} band /><div class="center"><h1>{t('lockedTitle')}</h1><p class="muted">{t('lockedText', { n: settings.idleMinutes })}</p></div></div>
    {#if app.passkey}
      <div class="panel"><div class="inner stack">
        {#if wrong}<Note bad>{wrong}</Note>{/if}
        <button type="button" class="btn" disabled={busy} onclick={touch}><Icon name="finger" size={22} />{busy ? t('working') : t('pkUnlock')}</button>
        <button type="button" class="btn plain" onclick={() => (forgot = true)}>{t('pkLost')}</button>
      </div></div>
    {:else}
    <form class="panel" onsubmit={unlock}>
      <div class="inner stack">
        <div><PasswordField label={t('password')} bind:value={password} bad={!!wrong} focus />{#if wrong}<p class="hint bad" role="alert">{wrong}</p>{/if}</div>
        <button class="btn" disabled={!password || busy}>{busy ? t('working') : t('unlock')}</button>
        <button type="button" class="btn plain" onclick={() => (forgot = true)}>{t('forgot')}</button>
      </div>
    </form>
    {/if}
  </main>
{/if}

<style>
  .art { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 34px; padding: 40px 24px 28px; }
  .muted { color: var(--on-band-muted); }
  .panel { padding: 30px 20px max(24px, env(safe-area-inset-bottom)); background: var(--background); color: var(--text); }
  .inner { gap: 14px; max-width: 420px; margin: 0 auto; }
</style>
