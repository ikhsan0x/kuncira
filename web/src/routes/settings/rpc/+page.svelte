<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import { openChain } from '#lib/chain/index.ts'
  import type { Network } from '#lib/chain/networks.ts'
  import { checkRpcUrl, WrongNetwork } from '#lib/chain/endpoint.ts'
  import { t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  let texts = $state<Record<string, string>>({ ...app.data.rpc })
  let notes = $state<Record<string, { good: boolean; text: string }>>({})
  let busy = $state('')
  async function save(e: SubmitEvent, network: Network) {
    e.preventDefault()
    const url = checkRpcUrl(texts[network.id] ?? '')
    if (!url) { notes[network.id] = { good: false, text: t('rpcBad') }; return }
    busy = network.id
    try {
      await openChain(network, url)
      await app.setRpc(network, url)
      notes[network.id] = { good: true, text: t('rpcSaved', { network: network.name }) }
    } catch (e) { notes[network.id] = { good: false, text: e instanceof WrongNetwork ? t('rpcWrong', { network: network.name }) : t('rpcDown') } }
    busy = ''
  }
  async function reset(network: Network) { await app.setRpc(network, null); texts[network.id] = ''; delete notes[network.id] }
</script>

<Bar title={t('rpc')} back="#/settings" />
<main class="page">
  <p class="muted">{t('rpcText')}</p>
  {#each app.networks as n (n.id)}
    <form class="stack tight" onsubmit={(e) => save(e, n)}>
      <div><label class="label" for="rpc-{n.id}">{t('rpcUrl', { network: n.name })}</label><div class="field"><input id="rpc-{n.id}" type="url" class="mono" bind:value={texts[n.id]} placeholder={n.rpc[0]} autocomplete="off" spellcheck="false" /></div>
        {#if notes[n.id]}<p class={['hint', notes[n.id]!.good ? 'good' : 'bad']} role="status">{notes[n.id]!.text}</p>{/if}</div>
      <div class="row"><button class="link" disabled={!texts[n.id]?.trim() || busy === n.id}>{busy === n.id ? t('working') : t('save')}</button>{#if app.data.rpc[n.id]}<button type="button" class="link" onclick={() => reset(n)}>{t('rpcReset')}</button>{/if}</div>
    </form>
  {/each}
</main>

<style>
  .link:disabled { color: var(--text-muted); cursor: not-allowed; }
  .row { gap: 24px; }
</style>
