<script lang="ts">
  import { app } from '#lib/app.svelte.ts'
  import EraseForm from '#lib/screens/EraseForm.svelte'
  import { settings, t, type Theme } from '#lib/settings.svelte.ts'
  import type { Language } from '#lib/i18n.ts'
  import Icon from '#lib/ui/Icon.svelte'
  let erasing = $state(false)
  const changed = $derived(Object.keys(app.data.rpc).length)
</script>

<svelte:head><title>{t('settings')} · Kuncira</title></svelte:head>
<main class="page">
  <h1>{t('settings')}</h1>
  <section><h3>{t('security')}</h3><ul class="card list">
    <li><a class="set" href="#/settings/seed"><span class="grow">{t('showSeed')}</span><Icon name="next" size={18} /></a></li>
    <li><label class="set"><span class="grow">{t('autoLock')}</span><select value={settings.idleMinutes} onchange={(e) => app.setIdle(Number(e.currentTarget.value))}>{#each [1, 5, 15] as n (n)}<option value={n}>{t('minutes', { n })}</option>{/each}</select></label></li>
    {#if app.passkey}
      <li class="set"><span class="grow">{t('cloudBackup')}</span><span class={['muted', { red: app.data.cloud !== 'cloud' }]}>{t(app.data.cloud === 'cloud' ? 'cloudYes' : 'cloudWait')}</span></li>
      <li><a class="set" href="#/settings/seed"><span class="grow">{t('paperBackup')}</span><span class={['muted', { red: !app.data.paper }]}>{t(app.data.paper ? 'paperYes' : 'paperNo')}</span><Icon name="next" size={18} /></a></li>
    {:else}<li><a class="set" href="#/settings/password"><span class="grow">{t('changePass')}</span><Icon name="next" size={18} /></a></li>{/if}
  </ul></section>
  <section><h3>{t('data')}</h3><ul class="card list">
    <li><a class="set" href="#/settings/networks"><span class="grow">{t('networks')}</span><span class="muted">{t('networksOn', { n: app.networks.length, total: app.available.length })}</span><Icon name="next" size={18} /></a></li>
    <li><a class="set" href="#/apps"><span class="grow">{t('apps')}</span><span class="muted">{app.data.apps.length || ''}</span><Icon name="next" size={18} /></a></li>
    <li><a class="set" href="#/settings/rpc"><span class="grow">{t('rpc')}</span><span class="muted">{changed ? t('rpcCustom', { n: changed }) : t('rpcDefault')}</span><Icon name="next" size={18} /></a></li>
    <li><a class="set" href="#/settings/history"><span class="grow">{t('fullHistory')}</span><span class="muted">{app.data.etherscanKey ? 'Etherscan' : t('off')}</span><Icon name="next" size={18} /></a></li>
    <li><label class="set"><span class="grow">{t('testnets')}</span><input type="checkbox" role="switch" checked={app.data.testnets} onchange={(e) => app.setTestnets(e.currentTarget.checked)} /></label></li>
  </ul></section>
  <section><h3>{t('app')}</h3><ul class="card list">
    <li><label class="set"><span class="grow">{t('language')}</span><select value={settings.language} onchange={(e) => settings.setLanguage(e.currentTarget.value as Language)}><option value="id">Indonesia</option><option value="en">English</option></select></label></li>
    <li><label class="set"><span class="grow">{t('theme')}</span><select value={settings.theme} onchange={(e) => settings.setTheme(e.currentTarget.value as Theme)}><option value="auto">{t('themeAuto')}</option><option value="light">{t('themeLight')}</option><option value="dark">{t('themeDark')}</option></select></label></li>
    <li class="set"><span class="grow">{t('version')}</span><span class="muted small mono">{app.version}</span></li>
    <li><a class="set" href="https://github.com/ikhsan0x/kuncira" target="_blank" rel="noreferrer noopener"><span class="grow">{t('source')}</span><Icon name="ext" size={18} /></a></li>
    <li><a class="set" href="{t('siteUrl')}/terms" target="_blank" rel="noreferrer noopener"><span class="grow">{t('terms')}</span><Icon name="ext" size={18} /></a></li>
    <li><a class="set" href="{t('siteUrl')}/privacy" target="_blank" rel="noreferrer noopener"><span class="grow">{t('privacy')}</span><Icon name="ext" size={18} /></a></li>
  </ul></section>
  {#if erasing}<EraseForm />{:else}<button type="button" class="btn plain red" onclick={() => (erasing = true)}>{t('erase')}</button>{/if}
</main>

<style>
  h3 { margin-bottom: 8px; }
  .card { padding: 2px 16px; }
  li:last-child { border-bottom: 0; }
  .set { display: flex; align-items: center; gap: 12px; min-height: 52px; color: var(--text); text-decoration: none; }
  select { max-width: 60%; min-height: 44px; border: 0; background: transparent; color: var(--text-muted); text-align: right; font-size: 15px; }
  option { color: var(--text); background: var(--surface); }
  .red { color: var(--danger); }
</style>
