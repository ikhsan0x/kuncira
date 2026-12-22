<script lang="ts">
  import { t } from '../settings.svelte'
  import Icon from './Icon.svelte'
  let { label, value = $bindable(''), fresh = false, bad = false, focus = false }: { label: string; value?: string; fresh?: boolean; bad?: boolean; focus?: boolean } = $props()
  const id = $props.id()
  let shown = $state(false)
  let input: HTMLInputElement
  $effect(() => { if (focus) input.focus() })
</script>

<div>
  <label class="label" for={id}>{label}</label>
  <div class={['field', { bad }]}>
    <input bind:this={input} {id} type={shown ? 'text' : 'password'} bind:value autocomplete={fresh ? 'new-password' : 'current-password'} autocapitalize="off" spellcheck="false" aria-invalid={bad} />
    <button type="button" class="icon" aria-label={t(shown ? 'passHide' : 'passShow')} onclick={() => (shown = !shown)}><Icon name="eye" /></button>
  </div>
</div>
