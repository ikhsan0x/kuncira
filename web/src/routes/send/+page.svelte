<script lang="ts">
  import { goto } from '$app/navigation'
  import { page } from '$app/state'
  import { amountOf, app, valueOf } from '#lib/app.svelte.ts'
  import { parseAmount, showCents, showExact, toCents } from '#lib/amount.ts'
  import { checkAddress, kindOf, shortAddress } from '#lib/chain/index.ts'
  import { type Prepared, type Speed, TransferError } from '#lib/chain/types.ts'
  import { dollars, settings, t } from '#lib/settings.svelte.ts'
  import { addressProblem } from '#lib/ui/address-text.ts'
  import Bar from '#lib/ui/Bar.svelte'
  import Coin from '#lib/ui/Coin.svelte'
  import FullAddress from '#lib/ui/FullAddress.svelte'
  import Icon from '#lib/ui/Icon.svelte'
  import KeyMark from '#lib/ui/KeyMark.svelte'
  import Note from '#lib/ui/Note.svelte'
  import Scanner from '#lib/ui/Scanner.svelte'

  const NOTES = { activation: 'noteActivation', 'first-token': 'noteFirstToken', 'token-account': 'noteTokenAccount', unused: 'noteUnused', waiting: 'noteWaiting', refund: 'noteRefund', memo: 'noteMemo', 'new-account': 'noteNewAccount' } as const
  /** Notes that do not explain the fee. */
  const QUIET = ['unused', 'waiting', 'memo', 'new-account']
  const SPEEDS = { slow: 'speedSlow', normal: 'speedNormal', fast: 'speedFast' } as const
  const duration = (minutes: number) => (minutes >= 1440 ? t('oneDay') : minutes === 60 ? t('oneHour') : t('minutes', { n: minutes }))
  const id = (h: { network: { id: string }; asset: string }) => `${h.network.id}/${h.asset}`
  const choices = $derived(app.visible.filter((h) => h.balance > 0n))
  let picked = $state(page.url.hash.split('?')[1] ?? '')
  // Chosen once. The list is sorted by value, and a new price must never swap the coin under the form.
  $effect.pre(() => { if (!picked && choices[0]) picked = id(choices[0]) })
  const holding = $derived(app.holdings.find((h) => id(h) === picked))
  const options = $derived(holding && !choices.includes(holding) ? [...choices, holding] : choices)
  const native = $derived(holding && app.find(holding.network.id, 'native'))
  let recipient = $state('')
  let text = $state('')
  let all = $state(false)
  let speed = $state<Speed>('normal')
  let memo = $state('')
  let tried = $state(false)
  let scanning = $state(false)
  let busy = $state(false)
  let error = $state<{ field?: 'to' | 'amount'; text: string; gas?: boolean } | null>(null)
  let prepared = $state.raw<Prepared | null>(null)

  const to = $derived(holding ? checkAddress(holding.network, recipient) : null)
  const amount = $derived(holding ? parseAmount(text.replace(settings.separators.decimal, '.'), holding.decimals) : null)
  const toError = $derived(recipient.trim() && to?.problem && (tried || recipient.length > 20 || !['short', 'length'].includes(to.problem)) ? addressProblem(to, holding!.network, recipient) : '')
  const amountError = $derived.by(() => {
    if (!holding || !text || all) return ''
    if (amount === null) return (text.split(settings.separators.decimal)[1] ?? '').length > holding.decimals ? t('amountPrecise', { symbol: holding.symbol, n: holding.decimals }) : t('amountBad', { example: `0${settings.separators.decimal}05` })
    if (amount === 0n) return tried ? t('amountZero') : ''
    return amount > holding.balance ? t('amountOver', { amount: amountOf(holding), symbol: holding.symbol }) : ''
  })
  const memoLimit = $derived(holding ? kindOf(holding.network).memo : undefined)
  /** Some networks take a number instead of a text, which has a name of its own. */
  const tag = $derived(!!holding && !!kindOf(holding.network).tag)
  const memoLong = $derived(!!memoLimit && (tag ? !/^(\d{1,10})?$/.test(memo.trim()) || Number(memo) > 0xffff_ffff : new TextEncoder().encode(memo.trim()).length > memoLimit))
  const value = $derived(holding && amount !== null && amount > 0n ? valueOf(holding, amount) : null)

  function change() { prepared = null; error = null }
  /** Some addresses hold the memo as well. */
  function entered(e: Event & { currentTarget: HTMLInputElement }) {
    change()
    const found = holding && checkAddress(holding.network, e.currentTarget.value)
    if (found?.address && found.memo !== undefined) memo = found.memo
  }
  function typed(e: Event & { currentTarget: HTMLInputElement }) {
    // Phones offer a dot or a comma. Show the one this language uses, so the number is never ambiguous.
    text = e.currentTarget.value.replace(/[.,]/g, settings.separators.decimal)
    e.currentTarget.value = text
    all = false
    change()
  }
  async function review(e: SubmitEvent) {
    e.preventDefault()
    tried = true
    if (!holding || !native || !to?.address || busy || memoLong || (!all && (!amount || amountError))) return
    busy = true
    change()
    const [h, target] = [holding, to.address]
    try {
      const chain = await app.chain(h.network)
      const result = await chain.prepare({ from: app.ownerOn(h.network), to: target, holding: h, native, amount: all ? 'all' : amount!, speed, pending: app.waitingOn(h.network), memo: memoLimit ? memo.trim() : '' })
      if (holding && id(holding) === id(h) && to?.address === target) prepared = result
    } catch (e) {
      const values = { network: h.network.name, symbol: h.network.native.symbol, amount: amountOf(h) }
      const problem = e instanceof TransferError ? e.problem : null
      if (problem === 'gas') error = { field: 'amount', text: t('gasNone', values), gas: true }
      else if (problem === 'self' || problem === 'contract' || problem === 'invalid') error = { field: 'to', text: t(problem === 'self' ? 'selfTransfer' : problem === 'contract' ? 'contractRecipient' : 'invalidRecipient', values) }
      else if (problem === 'busy') error = { text: t('sendBusy') }
      else if (problem === 'waiting') error = { field: 'amount', text: t('waitingCoins', { ...values, n: kindOf(h.network).speeds!.normal }) }
      else if (problem === 'min-new' || problem === 'min-left' || problem === 'min-send') error = { field: 'amount', text: t(problem === 'min-new' ? 'minNew' : problem === 'min-left' ? 'minLeft' : 'minSend', { ...values, amount: showExact((e as TransferError).least, h.network.native.decimals, settings.separators) }) }
      else if (problem === 'reserve') error = { field: 'amount', text: t('reserve', { ...values, amount: showExact((e as TransferError).least, h.network.native.decimals, settings.separators) }) }
      else if (problem === 'tag') error = { text: t('tagNeeded') }
      else if (problem === 'refusal') error = { field: 'to', text: t('refusal', { symbol: h.symbol }) }
      else if (problem === 'token-contract') error = { field: 'to', text: t('tokenContract') }
      else if (problem === 'balance') error = { field: 'amount', text: t('amountOver', { ...values, symbol: h.symbol }) }
      else if (problem === 'amount') error = { field: 'amount', text: t('amountZero') }
      else if (problem === 'frozen') error = { text: t('frozen', { symbol: h.symbol }) }
      else error = { text: t(problem === 'rejected' ? 'rejected' : 'prepareFailed', values) }
    }
    busy = false
  }
  async function send() {
    if (!prepared || !holding || busy) return
    busy = true
    error = null
    try {
      const { network } = holding
      const hash = await app.send(network, holding, prepared)
      await goto(`#/tx/${network.id}/${hash}`, { replaceState: true })
    } catch (e) { error = { text: e instanceof TransferError && e.problem === 'expired' ? t('expired') : t('sendFailed', { reason: (e as Error).message }) }; prepared = null }
    busy = false
  }
  // Everything below comes from the signed bytes, not from the form.
  const view = $derived.by(() => {
    if (!prepared || !holding || !native) return null
    const { transfer: x, maxFee } = prepared
    const [s, symbol] = [settings.separators, native.symbol]
    const isNative = x.asset === 'native'
    const cents = holding.price ? toCents(x.amount, holding.decimals, holding.price) : null
    const feeCents = native.price ? toCents(maxFee, native.decimals, native.price) : null
    const own = app.ownAccount(x.to)
    return {
      to: x.to, memo: x.memo, amount: `${showExact(x.amount, holding.decimals, s)}`, value: cents !== null && !holding.network.testnet ? showCents(cents, s) : null,
      fee: `${showExact(maxFee, native.decimals, s)} ${symbol}`, feeValue: feeCents && !holding.network.testnet ? dollars(showCents(feeCents, s)) : '',
      total: isNative ? `${showExact(x.amount + maxFee, native.decimals, s)} ${symbol}` : `${showExact(x.amount, holding.decimals, s)} ${holding.symbol}`,
      relation: own ? t('ownRecipient', { name: own }) : app.hasSentTo(x.to) ? t('knownRecipient') : t('newRecipient'), familiar: !!own || app.hasSentTo(x.to),
      // The second test needs no price, because a dishonest server could hide it.
      high: (cents !== null && feeCents !== null && feeCents > 100n && feeCents * 10n > cents) || maxFee * 10n >= native.balance,
    }
  })
</script>

{#if scanning && holding}<Scanner network={holding.network} onaddress={(a, note) => { recipient = a; if (note) memo = note; scanning = false; change() }} onclose={() => (scanning = false)} />{/if}
<Bar title={t(view ? 'review' : 'send')} onback={view ? () => (prepared = null) : () => history.back()} />
<main class={['page', { roomy: true, reviewing: view }]}>
  {#if !holding || !native}<p class="muted">{t('nothingToSend')}</p><a class="btn" href="#/receive">{t('receive')}</a>
  {:else}
    <form class="stack form" onsubmit={review} inert={!!view}>
      <div>
        <label class="label" for="coin">{t('coin')}</label>
        <div class="field coin"><Coin symbol={holding.symbol} size={36} />
          <select id="coin" value={id(holding)} onchange={(e) => { picked = e.currentTarget.value; text = ''; memo = ''; all = false; change() }}>{#each options as h (id(h))}<option value={id(h)}>{h.name} ({h.symbol}), {h.network.name}</option>{/each}</select><Icon name="down" size={20} /></div>
        <p class="hint">{t('have', { network: holding.network.name, amount: amountOf(holding), symbol: holding.symbol })}</p>
      </div>
      <div>
        <label class="label" for="to">{t('recipient')}</label>
        <div class={['field', { bad: toError || error?.field === 'to' }]}><input id="to" class="mono" bind:value={recipient} oninput={entered} placeholder="{kindOf(holding.network).start.split(', ')[0] || holding.network.name}…" autocomplete="off" autocapitalize="off" spellcheck="false" aria-invalid={!!toError} aria-describedby="to-hint" />
          <button type="button" class="icon link-color" aria-label={t('scan')} onclick={() => (scanning = true)}><Icon name="scan" /></button></div>
        <div id="to-hint" aria-live="polite">{#if toError || error?.field === 'to'}<p class="hint bad"><Icon name="alert" size={18} width={2} /><span>{toError || error?.text}</span></p>{/if}</div>
      </div>
      <div>
        <div class="label"><label for="amount">{t('amount')}</label><button type="button" class="link all" aria-pressed={all} onclick={() => { all = true; text = showExact(holding.balance, holding.decimals, { group: '', decimal: settings.separators.decimal }); change() }}>{t('sendAll')}</button></div>
        <div class={['field amount', { bad: amountError || error?.field === 'amount' }]}><input id="amount" inputmode="decimal" value={text} oninput={typed} placeholder="0" autocomplete="off" aria-invalid={!!amountError} aria-describedby="amount-hint" /><b class="muted">{holding.symbol}</b></div>
        <div id="amount-hint" aria-live="polite">
          {#if amountError || error?.field === 'amount'}<p class="hint bad"><Icon name="alert" size={18} width={2} /><span>{amountError || error?.text}</span></p>
          {:else if value}<p class="hint">{t('about', { value: dollars(value) })}</p>{/if}
        </div>
      </div>
      {#if memoLimit}
        <div><label class="label" for="memo">{t(tag ? 'tag' : 'memo')}</label>
          <div class={['field', { bad: memoLong }]}><input id="memo" class="mono" inputmode={tag ? 'numeric' : 'text'} bind:value={memo} oninput={change} autocomplete="off" autocapitalize="off" spellcheck="false" aria-invalid={memoLong} aria-describedby="memo-hint" /></div>
          <p id="memo-hint" class={['hint', { bad: memoLong }]}>{t(tag ? (memoLong ? 'tagWrong' : 'tagText') : memoLong ? 'memoLong' : 'memoText')}</p></div>
      {/if}
      {#if kindOf(holding.network).speeds}
        <fieldset class="speeds" aria-describedby="speed-hint"><legend class="label">{t('speed')}</legend>
          {#each Object.entries(kindOf(holding.network).speeds!) as [name, minutes] (name)}<label><input type="radio" name="speed" value={name} bind:group={speed} onchange={change} /><b>{t(SPEEDS[name as Speed])}</b><small>{duration(minutes)}</small></label>{/each}</fieldset>
        <p id="speed-hint" class="hint speed-hint">{t('speedText')}</p>
      {/if}
      {#if error && !error.field}<Note bad>{error.text}</Note>{/if}
      <div class="bottom stack tight go">
        <button class="btn" disabled={busy || !recipient || !text || !!toError || !!amountError || memoLong || !app.online}>{t(busy && !view ? 'preparing' : 'next')}</button>
        {#if error?.gas}<a class="btn line" href="#/receive/{holding.network.id}"><Icon name="recv" size={20} width={2} />{t('gasReceive', { symbol: native.symbol })}</a>{/if}
      </div>
    </form>
    {#if view}
      <section class="stack review" aria-label={t('review')}>
        <div><p class="big" data-testid="review-amount">{view.amount} {holding.symbol}</p>{#if view.value}<p class="muted">{t('about', { value: dollars(view.value) })}</p>{/if}</div>
        <div class="card stack tight"><div class="row between"><h2>{t('toLabel')}</h2><KeyMark address={view.to} width={66} /></div><FullAddress address={view.to} large /></div>
        {#if view.familiar || !prepared?.notes?.includes('unused')}<Note icon={view.familiar ? 'check' : 'alert'}>{view.relation}</Note>{/if}
        {#if holding.network.testnet}<Note icon="alert">{t('testCoins')}</Note>{/if}
        {#each prepared?.notes as note (note)}<Note icon={note === 'refund' ? 'check' : 'alert'} bad={note === 'memo' || (view.high && !QUIET.includes(note) && note !== 'refund')}>{t(NOTES[note], { network: holding.network.name, symbol: holding.symbol, coin: native.symbol })}</Note>{/each}
        {#if view.high && !prepared?.notes?.some((n) => !QUIET.includes(n))}<Note bad>{t('highFee')}</Note>{/if}
        <dl class="facts">
          {#if view.memo}<div><dt>{t(tag ? 'tag' : 'memo')}</dt><dd class="mono">{view.memo}</dd></div>{/if}
          <div><dt>{t('from')}</dt><dd>{app.accountName}{#if !kindOf(holding.network).receive}, <span class="nowrap">{shortAddress(app.addressOn(holding.network))}</span>{/if}</dd></div>
          <div><dt>{t('network')}</dt><dd>{holding.network.name}</dd></div>
          <div><dt>{t('maxFee')}</dt><dd>{view.fee}{#if view.feeValue}, <span class="nowrap">{view.feeValue}</span>{/if}</dd></div>
          <div><dt>{t('totalOut')}</dt><dd class="strong">{view.total}</dd></div>
        </dl>
        <div class="bottom stack tight"><p class="small muted center">{t('irreversible')}</p>
          <button type="button" class="btn" disabled={busy || !app.online} onclick={send}><Icon name="send" size={20} width={2} />{busy ? t('sending') : t('sendNow', { amount: view.amount, symbol: holding.symbol })}</button>
          <button type="button" class="btn plain" disabled={busy} onclick={() => (prepared = null)}>{t('edit')}</button></div>
      </section>
    {/if}
  {/if}
</main>

<style>
  .form, .review { flex: 1; }
  .coin { min-height: 62px; padding-right: 14px; gap: 14px; }
  .coin select { font-weight: 700; }
  .link-color { color: var(--link); }
  .all { min-height: 32px; font-weight: 700; }
  .amount input { font-size: clamp(24px, 8vw, 34px); font-weight: 700; letter-spacing: -0.02em; padding: 6px 0; }
  .amount { padding-right: 16px; }
  .amount b { font-size: 18px; }
  .speeds { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; border: 0; padding: 0; margin: 0; min-width: 0; }
  .speeds label { position: relative; display: flex; flex-direction: column; align-items: center; justify-content: center; min-height: 62px; padding: 8px 6px; border: 2px solid var(--field-border); border-radius: 16px; text-align: center; cursor: pointer; }
  .speeds label:has(:checked) { border-color: var(--link); background: var(--accent-tint); color: var(--link); }
  .speeds label:has(:focus-visible) { outline: 3px solid var(--link); outline-offset: 2px; }
  .speeds input { position: absolute; opacity: 0; inset: 0; margin: 0; cursor: pointer; }
  .speeds small { color: var(--text-muted); }
  .speed-hint { margin-top: -10px; }
  .big { font-size: clamp(26px, 9vw, 40px); line-height: 1.1; font-weight: 700; letter-spacing: -0.03em; overflow-wrap: anywhere; }
  .review h2 { font-size: 15px; font-weight: 600; color: var(--text-muted); }
  .review { gap: 18px; }
  @media (max-width: 899px) { .reviewing .form { display: none; } }
  @media (min-width: 900px) {
    .page { display: grid; grid-template-columns: repeat(2, minmax(0, 480px)); gap: 20px 56px; align-items: start; align-content: start; }
    .review { padding: 26px; border-radius: var(--radius-panel); background: var(--background); }
    .review .card { background: var(--surface) !important; }
    .reviewing .go { display: none; }
  }
</style>
