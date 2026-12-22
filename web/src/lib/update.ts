// A new version waits until the user agrees, so the app never changes in the middle of a transfer.
export function listenForUpdates(onready: () => void): () => void {
  let waiting: ServiceWorker | null = null
  if (!('serviceWorker' in navigator)) return () => {}
  void navigator.serviceWorker.ready.then((registration) => {
    const check = () => {
      if (registration.waiting && navigator.serviceWorker.controller) { waiting = registration.waiting; onready() }
    }
    check()
    registration.addEventListener('updatefound', () => registration.installing?.addEventListener('statechange', check))
  })
  let asked = false
  navigator.serviceWorker.addEventListener('controllerchange', () => { if (asked) location.reload() })
  return () => { asked = true; waiting?.postMessage('activate') }
}
