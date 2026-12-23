<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import ReceiveAt from '#lib/screens/ReceiveAt.svelte'
  import { list, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Coin from '#lib/ui/Coin.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  const only = $derived(app.receivers.length === 1 ? app.receivers[0] : undefined)
</script>

{#if only}<ReceiveAt {...only} />
{:else}
  <Bar title={t('receive')} />
  <main class="page">
    <div><h1>{t('chooseNetwork')}</h1><p class="muted">{t('chooseNetworkText')}</p></div>
    <ul class="list">
      {#each app.receivers as { address, networks } (address)}
        <li><a class="item" href="#/receive/{networks[0]!.id}"><Coin symbol={networks[0]!.name} size={44} />
          <span class="grow"><b>{networks.length > 1 ? t('andMore', { network: networks[0]!.name, n: networks.length - 1 }) : networks[0]!.name}</b><small>{networks.length > 1 ? list(networks.map((n) => n.name)) : list([networks[0]!.native.symbol, ...networks[0]!.tokens.map((c) => c.symbol)])}</small></span><Icon name="next" size={20} /></a></li>
      {/each}
    </ul>
  </main>
{/if}

<style>
  h1 { margin-bottom: 10px; }
  .item { min-height: 74px; }
</style>
