// The page's side of the vault worker.
import type { VaultApi } from './worker'
import workerUrl from './worker?worker&url'

type Remote = { [K in keyof VaultApi]: (...args: Parameters<VaultApi[K]>) => Promise<Awaited<ReturnType<VaultApi[K]>>> }

type Policy = { createScriptURL(url: string): unknown }
type Factory = { createPolicy(name: string, rules: { createScriptURL(url: string): string }): Policy }
/** The content security policy only lets this named policy start a worker. */
function trusted(url: string): unknown {
  const factory = (globalThis as { trustedTypes?: Factory }).trustedTypes
  if (!factory) return url
  return factory.createPolicy('kuncira-worker', { createScriptURL: (u) => { if (u !== workerUrl) throw new TypeError('Unexpected worker'); return u } }).createScriptURL(url)
}

export function openVault(onLock: () => void): Remote {
  const worker = new Worker(trusted(workerUrl) as string, { type: 'module' })
  const waiting = new Map<number, { resolve: (v: unknown) => void; reject: (e: Error) => void }>()
  let next = 0
  worker.onmessage = ({ data }) => {
    if (data.event === 'locked') return onLock()
    const call = waiting.get(data.id)
    waiting.delete(data.id)
    if (data.error) call?.reject(Object.assign(new Error(data.error.message), { name: data.error.name }))
    else call?.resolve(data.value)
  }
  worker.onerror = () => {
    for (const call of waiting.values()) call.reject(new Error('The vault stopped working'))
    waiting.clear()
  }
  return new Proxy({} as Remote, {
    get: (_, method: string) => (...args: unknown[]) => new Promise((resolve, reject) => {
      const id = next++
      waiting.set(id, { resolve, reject })
      worker.postMessage({ id, method, args })
    }),
  })
}
