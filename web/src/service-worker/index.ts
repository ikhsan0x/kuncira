// Keeps the app itself available offline. Balances and other network answers are never stored here.
import { version } from '$app/env'
import { assets, immutable } from '$app/manifest'
import { self } from '$app/service-worker'

const CACHE = `kuncira-${version}`
// With hash routing, resolve() makes links such as #/send, so file addresses are built from this script's own folder.
const PAGE = new URL('./', self.location.href).pathname
// _headers is an instruction for the host, and .well-known is only read by Android. Many hosts do not serve one or the other,
// and one missing file would stop the whole installation.
const FILES = [PAGE, ...[...immutable, ...assets].map((a) => PAGE + a.path).filter((path) => path !== `${PAGE}_headers` && !path.startsWith(`${PAGE}.well-known/`))]

self.addEventListener('install', (event) => {
  // "reload" skips the browser cache, so a version is always stored whole.
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(FILES.map((url) => new Request(url, { cache: 'reload' })))))
})
self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys().then((keys) => Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k)))))
})
// The page sends this after the user agrees to update.
self.addEventListener('message', (event) => { if (event.data === 'activate') void self.skipWaiting() })
self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url)
  if (event.request.method !== 'GET' || url.origin !== self.location.origin) return
  const key = event.request.mode === 'navigate' ? PAGE : url.pathname
  event.respondWith(caches.open(CACHE).then((cache) => cache.match(key)).then((hit) => hit ?? fetch(event.request)))
})
