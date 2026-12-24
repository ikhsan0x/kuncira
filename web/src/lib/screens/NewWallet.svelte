<script lang="ts">
  import { app } from '../app.svelte'
  import { t } from '../settings.svelte'
  import Bar from '../ui/Bar.svelte'
  import NewPassword from '../ui/NewPassword.svelte'
  import Note from '../ui/Note.svelte'
  import SeedGrid from '../ui/SeedGrid.svelte'
  import WordQuiz from '../ui/WordQuiz.svelte'
  let { back }: { back: () => void } = $props()

  let count = $state<12 | 24>(12)
  let phrase = $state('')
  let error = $state('')
  let step = $state<1 | 2 | 3>(1)
  let password = $state('')
  let ready = $state(false)
  let busy = $state(false)

  async function make(n: 12 | 24) {
    count = n
    phrase = ''
    error = ''
    try { phrase = await app.newPhrase(n) } catch { error = t('randomFailed') }
  }
  void make(12)
  async function create(e: SubmitEvent) {
    e.preventDefault()
    if (!ready || busy) return
    busy = true
    try { await app.create(phrase, password) } catch (e) { error = t('createFailed', { reason: (e as Error).message }); busy = false }
  }
</script>

<svelte:window onbeforeunload={(e) => { if (phrase) e.preventDefault() }} />
<div class="view">
  <Bar title={t('newWallet')} onback={() => (step === 1 ? back() : (step = step === 2 ? 1 : 2))} />
  <main class="page">
    <p class="small strong muted">{t('step', { n: step })}</p>
    {#if error}<Note bad>{error}</Note>{/if}
    {#if step === 1}
      <div class="stack tight"><h1>{t('seedTitle', { n: count })}</h1><p class="muted">{t('seedText')}</p></div>
      <div class="choice" role="group" aria-label={t('wordCount')}>
        {#each [12, 24] as const as n (n)}<button type="button" aria-pressed={count === n} onclick={() => make(n)}>{t('words', { n })}</button>{/each}
      </div>
      {#if phrase}<SeedGrid {phrase} />{/if}
      <Note bad>{t('seedWarn')}</Note>
      <button type="button" class="btn bottom-btn" disabled={!phrase} onclick={() => (step = 2)}>{t('seedDone')}</button>
    {:else if step === 2}
      <WordQuiz {phrase} onpass={() => (step = 3)} onback={() => (step = 1)} />
    {:else}
      <form class="stack fill" onsubmit={create}>
        <div class="stack tight"><h1>{t('passTitle')}</h1><p class="muted">{t('passText')}</p></div>
        <NewPassword bind:value={password} bind:ready />
        <button class="btn bottom-btn" disabled={!ready || busy}>{busy ? t('working') : t('passCreate')}</button>
      </form>
    {/if}
  </main>
</div>

<style>
  .choice { display: grid; grid-template-columns: 1fr 1fr; border: 1.5px solid var(--field-border); border-radius: var(--radius-control); overflow: hidden; }
  .choice button { min-height: 46px; border: 0; background: transparent; font-weight: 600; }
  .choice button[aria-pressed='true'] { background: var(--accent-tint); color: var(--link); font-weight: 700; }
  .bottom-btn { margin-top: auto; }
  .fill { flex: 1; }
</style>
