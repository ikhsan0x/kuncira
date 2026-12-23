<script lang="ts">
  import { app } from '../app.svelte'
  import type { Key } from '../i18n'
  import { t } from '../settings.svelte'
  import Bar from '../ui/Bar.svelte'
  import Icon from '../ui/Icon.svelte'
  import NewPassword from '../ui/NewPassword.svelte'
  import Note from '../ui/Note.svelte'
  import { checkPhrase } from '../vault/phrase'
  let { back }: { back: () => void } = $props()

  let text = $state('')
  let tried = $state(false)
  let step = $state<'phrase' | 'password'>('phrase')
  let password = $state('')
  let ready = $state(false)
  let busy = $state(false)
  let error = $state('')
  const check = $derived(checkPhrase(text))
  const message: Record<string, Key> = { word: 'importWord', length: 'importLength', checksum: 'importChecksum', ton: 'importTon', public: 'importPublic' }
  // Typing is not an error yet: the last word may be unfinished.
  const show = $derived(check.problem && check.problem !== 'empty' && (tried || check.problem === 'public' || check.words >= 12))

  function next(e: SubmitEvent) { e.preventDefault(); tried = true; if (!check.problem) step = 'password' }
  async function create(e: SubmitEvent) {
    e.preventDefault()
    if (!ready || busy) return
    busy = true
    try { await app.create(check.phrase, password); text = '' } catch (e) { error = t('createFailed', { reason: (e as Error).message }); busy = false }
  }
</script>

<div class="view">
  <Bar title={t('importBar')} onback={() => (step === 'phrase' ? back() : (step = 'phrase'))} />
  <main class="page">
    {#if step === 'phrase'}
      <form class="stack fill" onsubmit={next}>
        <div class="stack tight"><h1>{t('importTitle')}</h1><p class="muted">{t('importText')}</p></div>
        <div>
          <label class="label" for="phrase">{t('seedPhrase')}</label>
          <div class={['field', { bad: show }]}><textarea id="phrase" rows="4" bind:value={text} autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false" aria-invalid={!!show}></textarea></div>
          <div aria-live="polite">
            {#if show && check.problem}<p class="hint bad"><Icon name="alert" size={18} width={2} /><span>{t(message[check.problem]!, { word: check.unknown ?? '', n: check.words })}</span></p>
            {:else if !check.problem}<p class="hint good"><Icon name="check" size={18} width={2.4} /><span>{t('importOk', { n: check.words })}</span></p>{/if}
          </div>
        </div>
        <Note bad>{t('importWarn')}</Note>
        <button class="btn bottom-btn" disabled={!text.trim() || check.problem === 'public'}>{t('importGo')}</button>
      </form>
    {:else}
      <form class="stack fill" onsubmit={create}>
        <div class="stack tight"><h1>{t('passTitle')}</h1><p class="muted">{t('passText')}</p></div>
        {#if error}<Note bad>{error}</Note>{/if}
        <NewPassword bind:value={password} bind:ready />
        <button class="btn bottom-btn" disabled={!ready || busy}>{busy ? t('working') : t('importBar')}</button>
      </form>
    {/if}
  </main>
</div>

<style>
  .fill { flex: 1; }
  .bottom-btn { margin-top: auto; }
</style>
