// The wallet that a page in Kuncira's browser sees: EIP-1193, announced as in EIP-6963. It runs before the page does, inside the page.
// So nothing here is a secret or a guard: a page can read and change all of it. What is allowed is decided in Browser.kt.
(() => {
  const ICON = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 512 512'%3E%3Crect width='512' height='512' rx='116' fill='%230E4B3A'/%3E%3Cpath fill='%23C79A3B' transform='translate(64 64) scale(6)' d='M36 16a12 12 0 0 1 24 0a12 12 0 0 1 -24 0zM44 16a4 4 0 0 0 8 0a4 4 0 0 0 -8 0zM4 4L16 4L16 40L40 16L48 24L36 36L60 60L44 60L28 44L16 56L16 60L4 60z'/%3E%3C/svg%3E"
  const bridge = window.kunciraBridge
  // Only the page itself can ask, and nothing that sits inside it.
  if (!bridge || window.top !== window || !window.isSecureContext) return
  const waiting = new Map()
  const listeners = new Map()
  let last = 0
  let chainId = null

  const failure = ({ code, message, data }) => Object.assign(new Error(message), { code, ...(data !== undefined && { data }) })
  const emit = (event, data) => {
    for (const run of [...(listeners.get(event) ?? [])]) try { run.call(provider, data) } catch (e) { setTimeout(() => { throw e }) }
  }
  bridge.onmessage = ({ data }) => {
    const said = JSON.parse(data)
    if (said.event) {
      if (said.event === 'chainChanged') chainId = said.data
      return emit(said.event, said.data)
    }
    const asked = waiting.get(said.id)
    waiting.delete(said.id)
    if (said.error) return asked?.reject(failure(said.error))
    if (asked?.method === 'eth_chainId') {
      if (chainId === null) emit('connect', { chainId: said.result })
      chainId = said.result
    }
    asked?.resolve(said.result)
  }

  const request = (asked) => new Promise((resolve, reject) => {
    const { method, params } = asked ?? {}
    if (typeof method !== 'string' || !method) return reject(failure({ code: -32600, message: 'The method is missing' }))
    let text
    try { text = JSON.stringify({ id: ++last, method, params }) } catch { return reject(failure({ code: -32602, message: 'The parameters cannot be sent' })) }
    if (text.length > 300_000) return reject(failure({ code: -32602, message: 'The parameters are too long' }))
    waiting.set(last, { method, resolve, reject })
    bridge.postMessage(text)
  })
  const on = (event, run) => {
    if (typeof run === 'function') listeners.set(event, [...(listeners.get(event) ?? []), run])
    return provider
  }
  const removeListener = (event, run) => {
    const all = [...(listeners.get(event) ?? [])]
    const at = all.lastIndexOf(run)
    if (at >= 0) all.splice(at, 1)
    listeners.set(event, all)
    return provider
  }
  const provider = {
    isKuncira: true,
    request, on, addListener: on, removeListener, off: removeListener,
    once(event, run) { const first = (data) => { removeListener(event, first); run.call(provider, data) }; return on(event, first) },
    isConnected: () => true,
    get chainId() { return chainId },
    // Older pages still use these.
    enable: () => request({ method: 'eth_requestAccounts' }),
    send: (asked, more) => (typeof asked === 'string' ? request({ method: asked, params: more }) : provider.sendAsync(asked, more)),
    sendAsync(asked, done) {
      request(asked).then((result) => done(null, { id: asked.id, jsonrpc: '2.0', result }), (error) => done(error, { id: asked?.id, jsonrpc: '2.0', error }))
    },
  }

  const info = Object.freeze({ uuid: crypto.randomUUID(), name: 'Kuncira', rdns: 'space.kevincode.kuncira', icon: ICON })
  const announce = () => window.dispatchEvent(new CustomEvent('eip6963:announceProvider', { detail: Object.freeze({ info, provider }) }))
  window.addEventListener('eip6963:requestProvider', announce)
  announce()
  if (!window.ethereum) {
    Object.defineProperty(window, 'ethereum', { value: provider, configurable: true, writable: true })
    window.dispatchEvent(new Event('ethereum#initialized'))
  }
})()
