<script lang="ts">
  import decodeQR from 'qr/decode.js'
  import { kindOf } from '../chain'
  import type { Network } from '../chain/networks'
  import type { Address } from '../chain/types'
  import { t } from '../settings.svelte'
  import Icon from './Icon.svelte'
  /** Looks for an address on a network, or for the link of an app. */
  type Goal = { network: Network; onaddress: (a: Address, memo?: string) => void; onlink?: undefined } | { network?: undefined; onaddress?: undefined; onlink: (link: string) => void }
  const { onclose, ...goal }: Goal & { onclose: () => void } = $props()
  let dialog: HTMLDialogElement
  let video: HTMLVideoElement
  let problem = $state('')

  $effect(() => {
    dialog.showModal()
    let stream: MediaStream | undefined
    let timer: ReturnType<typeof setTimeout>
    let stopped = false
    const canvas = document.createElement('canvas')
    const context = canvas.getContext('2d', { willReadFrequently: true })!
    const look = () => {
      if (stopped) return
      if (video.videoWidth) {
        const scale = Math.min(1, 640 / Math.max(video.videoWidth, video.videoHeight))
        canvas.width = Math.round(video.videoWidth * scale)
        canvas.height = Math.round(video.videoHeight * scale)
        context.drawImage(video, 0, 0, canvas.width, canvas.height)
        let text = ''
        try { text = decodeQR(context.getImageData(0, 0, canvas.width, canvas.height)) } catch { /* no code in view */ }
        if (text && goal.onlink) {
          if (text.startsWith('jabat:')) return goal.onlink(text)
          problem = t('scanAppOther')
        } else if (text && goal.network) {
          const found = kindOf(goal.network).fromScan(text)
          if (found.address) return goal.onaddress(found.address, found.memo)
          problem = t('scanOther', { network: goal.network.name })
        }
      }
      timer = setTimeout(look, 150)
    }
    navigator.mediaDevices?.getUserMedia({ video: { facingMode: 'environment' }, audio: false }).then(
      async (s) => { stream = s; if (stopped) return s.getTracks().forEach((track) => track.stop()); video.srcObject = s; await video.play(); look() },
      () => (problem = t('scanDenied')),
    ) ?? (problem = t('scanDenied'))
    return () => { stopped = true; clearTimeout(timer); stream?.getTracks().forEach((track) => track.stop()) }
  })
</script>

<dialog bind:this={dialog} aria-labelledby="scan" {onclose}>
  <header class="row"><button type="button" class="icon" aria-label={t('close')} onclick={() => dialog.close()}><Icon name="back" /></button><h1 id="scan">{t(goal.onlink ? 'scanApp' : 'scanTitle')}</h1></header>
  <div class="frame"><video bind:this={video} playsinline muted></video></div>
  <div class="stack tight center words"><p>{t(goal.onlink ? 'scanAppText' : 'scanText')}</p><p class="small soft">{t('scanPrivate')}</p>{#if problem}<p role="alert">{problem}</p>{/if}</div>
</dialog>

<style>
  dialog { width: 100%; max-width: none; height: 100%; max-height: none; margin: 0; padding: 14px 12px 32px; border: 0; background: #0b1210; color: #f2f7f4; }
  dialog[open] { display: flex; flex-direction: column; }
  h1 { font-size: 18px; letter-spacing: 0; }
  .frame { flex: 1; display: grid; place-items: center; }
  video { width: min(100%, 420px); aspect-ratio: 1; object-fit: cover; border: 4px solid var(--key); border-radius: 24px; background: #000; }
  .soft { color: #b3ccc1; }
</style>
