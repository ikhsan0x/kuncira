<script lang="ts">
  import { app, type SavedPermission } from '#lib/app.svelte.ts'
  import { shortAddress } from '#lib/chain/index.ts'
  import type { PermitKind } from '#lib/chain/types.ts'
  import { apps } from '#lib/dapp/apps.svelte.ts'
  import { list, showDate, t } from '#lib/settings.svelte.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import Note from '#lib/ui/Note.svelte'
  import { whatOf } from '#lib/ui/permission.ts'

  const DAY = 24 * 60 * 60_000
  type Row = { saved: SavedPermission; amount: bigint; network: string }
  let rows = $state.raw<Row[]>([])
  let failed = $state.raw<string[]>([])
  let loading = $state(true)
  let round = 0
  const usable = (p: SavedPermission) => (p.usable ?? 0) * 1000 > Date.now()

  /** The network knows what each permission allows now. The stored list only says where to look. */
  async function read(all: SavedPermission[]) {
    const now = ++round
    const found: Row[] = [], problems: string[] = [], over: SavedPermission[] = []
    await Promise.all(app.networks.map(async (network) => {
      const mine = all.filter((p) => p.networkId === network.id)
      if (!mine.length) return
      try {
        const amounts = await (await app.chain(network)).permissions!(app.ownerOn(network), mine.map((p) => ({ ...p, id: p.id === undefined ? undefined : BigInt(p.id), amount: 0n })))
        mine.forEach((saved, i) => {
          if (amounts[i] || usable(saved)) found.push({ saved, amount: amounts[i]!, network: network.name })
          // One that was given just now may not be in a block yet.
          else if (Date.now() - saved.time > DAY) over.push(saved)
        })
      } catch { problems.push(network.name) }
    }))
    if (now !== round) return
    rows = found.sort((a, b) => b.saved.time - a.saved.time)
    failed = problems
    loading = false
    await app.forgetPermissions(over)
  }
  // Read again after something was sent or settled, because that can be a permission that was taken back.
  const settled = $derived(app.sent.filter((i) => i.act && i.status !== 'pending').length)
  $effect(() => { void settled; void read(app.data.permissions.filter((p) => p.owner === app.address)) })
  const given = ({ saved: p, amount }: Row) => ({ kind: p.kind as PermitKind, asset: p.asset, amount, id: p.id === undefined ? undefined : BigInt(p.id), info: { symbol: p.symbol, decimals: p.decimals } })
</script>

<Bar title={t('permissions')} back="#/apps" />
<main class="page">
  {#if failed.length}<Note bad>{t('permissionsFail', { networks: list(failed) })}</Note>{/if}
  {#if rows.length}
    <p class="muted small">{t('permissionsText')}</p>
    <ul class="stack tight">
      {#each rows as r (r.saved)}
        <li class="card stack tight">
          <b class="what">{r.amount ? whatOf(given(r)) : r.saved.symbol}</b>
          <p class="muted small">{r.network}. {t('permissionBy', { app: r.saved.app, date: showDate(r.saved.time) })}</p>
          <div><p class="muted small">{t('permBy')}</p><FullAddress address={r.saved.spender} /></div>
          {#if usable(r.saved)}<Note>{t(r.amount ? 'signedAway' : 'permissionUnused')}</Note>{/if}
          {#if r.amount}<button type="button" class="btn line" aria-label={t('revokeOf', { symbol: r.saved.symbol || shortAddress(r.saved.asset) })} disabled={apps.waiting.length > 0} onclick={() => apps.takeBack(r.saved)}>{t('revoke')}</button>{/if}
        </li>
      {/each}
    </ul>
  {:else if loading}<p class="muted" role="status">{t('preparing')}</p>
  {:else if !failed.length}<div class="stack tight"><h2>{t('permissionsNone')}</h2><p class="muted">{t('permissionsNoneText')}</p></div>{/if}
</main>

<style>
  .what { font-size: 19px; overflow-wrap: anywhere; }
</style>
