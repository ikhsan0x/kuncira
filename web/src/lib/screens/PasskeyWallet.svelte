<script lang="ts">
  // Makes a wallet from a new passkey, or restores one. Each question to the browser has its own button, because some browsers
  // answer only right after a click.
  import { app } from '../app.svelte'
  import { forgetPasskey, makePasskey, type NewPasskey, readPasskey } from '../passkey'
  import { passkeyMessage } from '../passkey-message'
  import { showDateTime, t } from '../settings.svelte'
  import Bar from '../ui/Bar.svelte'
  import Icon from '../ui/Icon.svelte'
  import type { IconName } from '../ui/icons'
  import Note from '../ui/Note.svelte'
  import type { Key } from '../i18n'
  let { back, restoring = false }: { back: () => void; restoring?: boolean } = $props()

  let made = $state.raw<NewPasskey | null>(null)
  let busy = $state(false)
  let error = $state('')
  const facts: { icon: IconName; title: Key; text: Key }[] = [
    { icon: 'check', title: 'pkCloudTitle', text: 'pkCloudText' },
    { icon: 'lock', title: 'pkAccountTitle', text: 'pkAccountText' },
    { icon: 'clock', title: 'pkPaperTitle', text: 'pkPaperText' },
  ]

  /** A passkey without a wallet only confuses, so the password manager is asked to drop it. Never one that a wallet uses. */
  function drop() {
    if (!made || app.passkey) return
    void forgetPasskey(made.id)
    made.secret?.fill(0)
    made = null
  }
  async function run(work: () => Promise<boolean>) {
    if (busy) return
    busy = true
    error = ''
    try { if (!(await work())) error = t('pkNothing') } catch (e) {
      error = made ? `${passkeyMessage(e)} ${t('pkLeftover')}` : passkeyMessage(e)
      drop()
    }
    busy = false
  }
  const save = () => run(async () => { made = await makePasskey(t('pkName', { date: showDateTime(Date.now()) })); return made !== null })
  const open = () => run(async () => {
    const passkey = await readPasskey({ made: made ?? undefined })
    if (!passkey) return false
    await app.createFromPasskey(passkey)
    made?.secret?.fill(0)
    made = null
    return true
  })
  function leave() { drop(); back() }
</script>

<svelte:window onbeforeunload={(e) => { if (made) e.preventDefault() }} />
<div class="view">
  <Bar title={t(restoring ? 'importBar' : 'newWallet')} onback={leave} />
  <main class="page">
    {#if restoring}
      <div class="stack tight"><h1>{t('pkRestore')}</h1><p class="muted">{t('pkRestoreText')}</p></div>
      {#if error}<Note bad>{error}</Note><p class="muted">{t('pkNone')}</p>{/if}
      <button type="button" class="btn bottom-btn" disabled={busy} onclick={open}><Icon name="finger" size={22} />{t(busy ? 'working' : 'pkChoose')}</button>
    {:else if made}
      <p class="small strong muted">{t('pkStep', { n: 2, total: 2 })}</p>
      <div class="stack tight"><h1>{t('pkTestTitle')}</h1><p class="muted">{t('pkTestText')}</p></div>
      {#if error}<Note bad>{error}</Note>{/if}
      <button type="button" class="btn bottom-btn" disabled={busy} onclick={open}><Icon name="finger" size={22} />{t(busy ? 'working' : 'pkTest')}</button>
    {:else}
      <p class="small strong muted">{t('pkStep', { n: 1, total: 2 })}</p>
      <div class="stack tight"><h1>{t('pkTitle')}</h1><p class="muted">{t('pkText')}</p></div>
      {#if error}<Note bad>{error}</Note>{/if}
      <ul class="list">
        {#each facts as f (f.title)}<li><Icon name={f.icon} size={24} /><div><b>{t(f.title)}</b><p class="muted small">{t(f.text)}</p></div></li>{/each}
      </ul>
      <button type="button" class="btn bottom-btn" disabled={busy} onclick={save}><Icon name="finger" size={22} />{t(busy ? 'working' : 'pkSave')}</button>
    {/if}
  </main>
</div>

<style>
  .bottom-btn { margin-top: auto; }
  li { display: flex; align-items: flex-start; gap: 16px; padding: 14px 0; }
  li :global(svg) { flex: none; color: var(--link); }
</style>
