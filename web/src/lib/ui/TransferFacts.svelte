<script lang="ts">
  import { app } from '../app.svelte'
  import { kindOf, shortAddress } from '../chain'
  import type { Holding, Note as TransferNote } from '../chain/types'
  import { dollars, t } from '../settings.svelte'
  import FullAddress from './FullAddress.svelte'
  import KeyMark from './KeyMark.svelte'
  import Note from './Note.svelte'
  import type { TransferView } from './transfer'
  /** What a prepared transfer does, for the user to check. */
  let { view, notes, holding, native }: { view: TransferView; notes: TransferNote[]; holding: Holding; native: Holding } = $props()

  const NOTES = { activation: 'noteActivation', 'first-token': 'noteFirstToken', 'token-account': 'noteTokenAccount', unused: 'noteUnused', waiting: 'noteWaiting', refund: 'noteRefund', memo: 'noteMemo', 'new-account': 'noteNewAccount' } as const
  /** Notes that do not explain the fee. */
  const QUIET = ['unused', 'waiting', 'memo', 'new-account']
</script>

<div><p class="big" data-testid="review-amount">{view.amount} {holding.symbol}</p>{#if view.value}<p class="muted">{t('about', { value: dollars(view.value) })}</p>{/if}</div>
<div class="card stack tight"><div class="row between"><h2>{t('toLabel')}</h2><KeyMark address={view.to} width={66} /></div><FullAddress address={view.to} large /></div>
{#if view.familiar || !notes.includes('unused')}<Note icon={view.familiar ? 'check' : 'alert'}>{view.relation}</Note>{/if}
{#if holding.network.testnet}<Note icon="alert">{t('testCoins')}</Note>{/if}
{#each notes as note (note)}<Note icon={note === 'refund' ? 'check' : 'alert'} bad={note === 'memo' || (view.high && !QUIET.includes(note) && note !== 'refund')}>{t(NOTES[note], { network: holding.network.name, symbol: holding.symbol, coin: native.symbol })}</Note>{/each}
{#if view.high && !notes.some((n) => !QUIET.includes(n))}<Note bad>{t('highFee')}</Note>{/if}
<dl class="facts">
  {#if view.memo}<div><dt>{t(kindOf(holding.network).tag ? 'tag' : 'memo')}</dt><dd class="mono">{view.memo}</dd></div>{/if}
  <div><dt>{t('from')}</dt><dd>{app.accountName}{#if !kindOf(holding.network).receive}, <span class="nowrap">{shortAddress(app.addressOn(holding.network))}</span>{/if}</dd></div>
  <div><dt>{t('network')}</dt><dd>{holding.network.name}</dd></div>
  <div><dt>{t('maxFee')}</dt><dd>{view.fee}{#if view.feeValue}, <span class="nowrap">{view.feeValue}</span>{/if}</dd></div>
  <div><dt>{t('totalOut')}</dt><dd class="strong">{view.total}</dd></div>
</dl>

<style>
  .big { font-size: clamp(26px, 9vw, 40px); line-height: 1.1; font-weight: 700; letter-spacing: -0.03em; overflow-wrap: anywhere; }
  h2 { font-size: 15px; font-weight: 600; color: var(--text-muted); }
</style>
