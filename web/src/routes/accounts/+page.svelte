<script lang="ts">
  import { goto } from '$app/navigation'
  import { app } from '#lib/app.svelte.ts'
  import { shortAddress } from '#lib/chain/index.ts'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import KeyMark from '#lib/ui/KeyMark.svelte'
  let editing = $state(-1)
  let name = $state('')
  let busy = $state(false)
  async function use(i: number) { await app.use(i); await goto('#/') }
  async function add() { busy = true; await app.addAccount(); busy = false }
</script>

<Bar title={t('accounts')} />
<main class="page">
  <ul class="stack tight">
    {#each app.data.accounts as account, i (app.addresses[i]?.evm)}
      {@render row(account.name, i)}
    {/each}
  </ul>
  <p class="muted small">{t('accountsText')}</p>
  <button type="button" class="btn end" disabled={busy || app.data.accounts.length >= 50} onclick={add}><Icon name="plus" size={20} width={2} />{t('addAccount')}</button>
</main>

{#snippet row(label: string, i: number)}
  <li class={['card', { current: i === app.data.current }]}>
    <button type="button" class="pick" aria-current={i === app.data.current ? 'true' : undefined} onclick={() => use(i)}>
      <KeyMark address={app.addresses[i]?.evm ?? '0x'} width={104} label={t('keyOf', { name: label })} />
      <span class="grow"><b>{label}</b><small class="mono muted">{shortAddress(app.addresses[i]?.evm ?? '')}</small></span>
      {#if i === app.data.current}<Icon name="check" width={2.4} />{/if}
    </button>
    {#if editing === i}
      <form class="row" onsubmit={async (e) => { e.preventDefault(); await app.rename(i, name); editing = -1 }}>
        <div class="field"><input aria-label={t('accountName')} bind:value={name} maxlength="30" /></div><button class="btn">{t('save')}</button></form>
    {:else}<button type="button" class="link" onclick={() => { editing = i; name = label }}>{t('rename', { name: label })}</button>{/if}
  </li>
{/snippet}

<style>
  .card { padding: 14px 18px 6px; border: 2px solid transparent; }
  .current { border-color: var(--link); }
  .pick { display: flex; align-items: center; gap: 16px; width: 100%; min-height: 56px; padding: 0; border: 0; background: none; text-align: left; line-height: 1.35; }
  .pick b, .pick small { display: block; }
  form { padding: 8px 0 12px; }
  .end { margin-top: auto; }
</style>
