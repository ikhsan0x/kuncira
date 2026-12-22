<script lang="ts">
  import { app } from '../app.svelte'
  import { settings, t } from '../settings.svelte'
  import KeyMark from '../ui/KeyMark.svelte'
  import Import from './Import.svelte'
  import NewWallet from './NewWallet.svelte'
  let step = $state<'start' | 'new' | 'import'>('start')
  const back = () => (step = 'start')
  // Any address works here: it only shapes the drawing before a wallet exists.
  const SAMPLE = '0x303B1604E4Adbf19440609112C0A3E877C619806'
</script>

{#if step === 'new'}<NewWallet {back} />
{:else if step === 'import'}<Import {back} />
{:else}
  <main class="gate">
    <div class="row between top"><span class="name">Kuncira</span>
      <button type="button" class="link lang" lang={settings.language === 'id' ? 'en' : 'id'} onclick={() => settings.setLanguage(settings.language === 'id' ? 'en' : 'id')}>{settings.language === 'id' ? 'English' : 'Bahasa Indonesia'}</button></div>
    <div class="art"><KeyMark address={SAMPLE} width={520} /></div>
    <div class="stack words">
      <h1>{t('startTitle1')}<br />{t('startTitle2')}</h1>
      <p class="muted">{t('startText')}</p>
      <button type="button" class="btn band" onclick={() => (step = 'new')}>{t('startNew')}</button>
      <button type="button" class="btn band-line" onclick={() => (step = 'import')}>{t('startImport')}</button>
      <p class="muted small center">{t('beta')}<br />{t('startFoot', { version: app.version })}</p>
    </div>
  </main>
{/if}

<style>
  .gate { overflow: hidden; }
  .top { padding: 20px 24px 0; }
  .name { font-size: 20px; font-weight: 800; letter-spacing: -0.02em; }
  .lang { color: var(--on-band); }
  .art { flex: 1; display: flex; align-items: center; min-height: 190px; padding-left: 28px; }
  .words { gap: 14px; width: 100%; max-width: 520px; padding: 0 24px 30px; }
  .muted { color: var(--on-band-muted); }
  h1 { font-size: 38px; line-height: 1.1; letter-spacing: -0.03em; }
  @media (min-width: 900px) {
    .gate { display: grid; grid-template-columns: 1fr 1fr; grid-template-rows: auto 1fr; }
    .top { grid-column: 1 / -1; padding: 28px 40px 0; }
    .art { justify-content: flex-end; }
    .words { align-self: center; justify-self: center; }
    h1 { font-size: 52px; }
  }
</style>
