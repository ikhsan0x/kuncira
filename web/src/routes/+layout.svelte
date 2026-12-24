<script lang="ts">
  import '../app.css'
  import { page } from '$app/state'
  import { app } from '#lib/app.svelte.ts'
  import { listenForUpdates } from '#lib/update.ts'
  import { apps } from '#lib/dapp/apps.svelte.ts'
  import Message from '#lib/screens/Message.svelte'
  import Request from '#lib/screens/Request.svelte'
  import Start from '#lib/screens/Start.svelte'
  import Unlock from '#lib/screens/Unlock.svelte'
  import { t } from '#lib/settings.svelte.ts'
  import Icon from '#lib/ui/Icon.svelte'
  import type { IconName } from '#lib/ui/icons.ts'
  import Logo from '#lib/ui/Logo.svelte'
  import type { Key } from '#lib/i18n.ts'
  let { children } = $props()

  void app.start()
  const update = listenForUpdates(() => (app.updateReady = true))
  const route = $derived(page.url.hash.replace(/^#/, '') || '/')
  const links: { href: string; icon: IconName; key: Key; wide?: boolean; match: RegExp }[] = [
    { href: '#/', icon: 'wallet', key: 'wallet', match: /^\/($|token|send|receive|add-token)/ },
    { href: '#/history', icon: 'clock', key: 'history', match: /^\/(history|tx)/ },
    { href: '#/accounts', icon: 'users', key: 'accounts', wide: true, match: /^\/accounts/ },
    { href: '#/apps', icon: 'link', key: 'appsMenu', wide: true, match: /^\/apps/ },
    { href: '#/settings', icon: 'gear', key: 'settings', match: /^\/settings/ },
  ]
  // Forms take the whole screen on a phone, as in the design.
  const tabs = $derived(/^\/($|history|settings$)/.test(route))
</script>

{#if app.updateReady}
  <div class="update" role="status"><span class="grow">{t('updateReady')}</span><button type="button" class="link" onclick={update}>{t('updateGo')}</button></div>
{/if}
{#if app.status === 'open'}
  <div class={['app', { focused: !tabs }]}>
    <div class="view">{#key app.address}{@render children()}{/key}</div>
    <nav class="nav" aria-label={t('mainMenu')}>
      <span class="brand"><Logo height={30} /></span>
      {#each links as l (l.href)}<a href={l.href} class={{ wide: l.wide }} aria-current={l.match.test(route) ? 'page' : undefined}><Icon name={l.icon} /><span>{t(l.key)}</span></a>{/each}
      <button type="button" class="wide" onclick={() => app.lock()}><Icon name="lock" /><span>{t('lockNow')}</span></button>
    </nav>
  </div>
  {#if apps.current}{#key apps.current.id}<Request request={apps.current} />{/key}{/if}
{:else if app.status === 'locked'}<Unlock />
{:else if app.status === 'empty'}<div class="app solo"><Start /></div>
{:else if app.status === 'elsewhere'}<Message title={t('elsewhereTitle')} text={t('elsewhereText')} action={t('reload')} onaction={() => location.reload()} />
{:else if app.status === 'insecure'}<Message title={t('insecureTitle')} text={t('insecureText')} />
{:else if app.status === 'broken'}<Message title={t('brokenTitle')} text={t('brokenText')} />
{:else}<div class="gate"></div>{/if}

<style>
  .update { display: flex; align-items: center; gap: 16px; padding: 4px 20px; background: var(--accent-tint); font-size: 15px; }
  @media (max-width: 899px) { .focused .nav { display: none; } }
</style>
