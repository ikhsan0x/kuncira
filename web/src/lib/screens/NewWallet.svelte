<script lang="ts">
  import { app } from '../app.svelte'
  import { t } from '../settings.svelte'
  import Bar from '../ui/Bar.svelte'
  import Icon from '../ui/Icon.svelte'
  import NewPassword from '../ui/NewPassword.svelte'
  import Note from '../ui/Note.svelte'
  import SeedGrid from '../ui/SeedGrid.svelte'
  import { makeQuiz, type Question } from '../vault/quiz'
  let { back }: { back: () => void } = $props()

  let count = $state<12 | 24>(12)
  let phrase = $state('')
  let error = $state('')
  let step = $state<1 | 2 | 3>(1)
  let quiz = $state<Question[]>([])
  let at = $state(0)
  let wrong = $state(false)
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
  function ask() { quiz = makeQuiz(phrase.split(' ')); at = 0; wrong = false; step = 2 }
  function answer(word: string) {
    if (word === quiz[at]?.word) { wrong = false; at++ } else { quiz = makeQuiz(phrase.split(' ')); at = 0; wrong = true }
  }
  async function create(e: SubmitEvent) {
    e.preventDefault()
    if (!ready || busy) return
    busy = true
    try { await app.create(phrase, password) } catch (e) { error = t('createFailed', { reason: (e as Error).message }); busy = false }
  }
</script>

<svelte:window onbeforeunload={(e) => { if (phrase) e.preventDefault() }} />
<div class="view">
  <Bar title={t('newWallet')} onback={() => (step === 1 ? back() : step === 2 ? (step = 1) : ask())} />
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
      <button type="button" class="btn bottom-btn" disabled={!phrase} onclick={ask}>{t('seedDone')}</button>
    {:else if step === 2}
      <div class="stack tight"><h1>{t('verifyTitle')}</h1><p class="muted">{t('verifyText')}</p></div>
      {#if wrong}<Note bad>{t('verifyWrong')}</Note>{/if}
      <ol class="stack tight">
        {#each quiz as q, i (`${q.position} ${i}`)}
          <li>
            {#if i < at}<div class="row answered"><span class="grow">{t('verifyWord', { n: q.position })}</span><b>{q.word}</b><Icon name="check" size={20} width={2.2} /></div>
            {:else if i === at}<fieldset><legend>{t('verifyAsk', { n: q.position })}</legend><div class="two">{#each q.options as word (word)}<button type="button" class="btn line word" onclick={() => answer(word)}>{word}</button>{/each}</div></fieldset>
            {:else}<div class="waiting muted">{t('verifyWord', { n: q.position })}</div>{/if}
          </li>
        {/each}
      </ol>
      <div class="bottom stack tight">
        <button type="button" class="btn" disabled={at < quiz.length} onclick={() => (step = 3)}>{t('next')}</button>
        <button type="button" class="btn plain" onclick={() => (step = 1)}>{t('verifyBack')}</button>
      </div>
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
  legend { margin-bottom: 12px; font-size: 18px; font-weight: 700; }
  .answered, .waiting { min-height: 52px; padding: 0 16px; border-radius: var(--radius-control); background: var(--accent-tint); }
  .waiting { display: flex; align-items: center; background: none; border: 1.5px solid var(--divider); }
  .word { background: var(--surface); color: var(--text); font-weight: 600; }
</style>
