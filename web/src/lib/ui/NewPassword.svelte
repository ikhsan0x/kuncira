<script lang="ts">
  import { t } from '../settings.svelte'
  import { MIN_PASSWORD, judgePassword } from '../vault/password'
  import PasswordField from './PasswordField.svelte'
  let { value = $bindable(''), ready = $bindable(false), label }: { value?: string; ready?: boolean; label?: string } = $props()
  let again = $state('')
  const length = $derived([...value].length)
  const grade = $derived(judgePassword(value))
  $effect(() => { ready = grade !== 'short' && grade !== 'simple' && value === again })
</script>

<div>
  <PasswordField label={label ?? t('password')} bind:value fresh />
  <div class="meter {grade}" aria-hidden="true"><span></span><span></span><span></span><span></span></div>
  <p class={['hint', { bad: grade === 'simple' }]} aria-live="polite">{length < MIN_PASSWORD ? t('passShort', { n: length }) : grade === 'simple' ? t('passSimple') : t(grade === 'strong' ? 'passStrong' : 'passFair', { n: length })}</p>
</div>
<div>
  <PasswordField label={t('passAgain')} bind:value={again} fresh />
  {#if again && again !== value}<p class="hint" aria-live="polite">{t('passDiffer')}</p>{/if}
</div>

<style>
  .meter { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 6px; margin-top: 12px; }
  .meter span { height: 5px; border-radius: 3px; background: var(--divider); }
  .short span:first-child, .simple span:first-child { background: var(--field-border); }
  .fair span:nth-child(-n + 2), .strong span { background: var(--button); }
</style>
