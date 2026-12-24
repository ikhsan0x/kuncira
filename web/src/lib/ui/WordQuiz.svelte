<script lang="ts">
  // Checks what the user wrote on paper, word by word. One wrong answer starts it again with other words.
  import { t } from '../settings.svelte'
  import { makeQuiz } from '../vault/quiz'
  import Icon from './Icon.svelte'
  import Note from './Note.svelte'
  let { phrase, onpass, onback }: { phrase: string; onpass: () => void; onback: () => void } = $props()

  const fresh = () => makeQuiz(phrase.split(' '))
  let quiz = $state(fresh())
  let at = $state(0)
  let wrong = $state(false)
  function answer(word: string) {
    if (word === quiz[at]?.word) { wrong = false; at++ } else { quiz = fresh(); at = 0; wrong = true }
  }
</script>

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
  <button type="button" class="btn" disabled={at < quiz.length} onclick={onpass}>{t('next')}</button>
  <button type="button" class="btn plain" onclick={onback}>{t('verifyBack')}</button>
</div>

<style>
  legend { margin-bottom: 12px; font-size: 18px; font-weight: 700; }
  .answered, .waiting { min-height: 52px; padding: 0 16px; border-radius: var(--radius-control); background: var(--accent-tint); }
  .waiting { display: flex; align-items: center; background: none; border: 1.5px solid var(--divider); }
  .word { background: var(--surface); color: var(--text); font-weight: 600; }
</style>
