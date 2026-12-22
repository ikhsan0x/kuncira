import { createPublicClient, defineChain, fallback, http, type PublicClient } from 'viem'
import { MULTICALL, type Network } from './networks'

export class WrongChain extends Error {
  override name = 'WrongChain'
}
type Entry = { client: PublicClient; checked?: Promise<void> }
const cache = new Map<string, Entry>()

/** Accepts https, or plain http for a node on this computer. */
export function checkRpcUrl(text: string): string | null {
  try {
    const url = new URL(text.trim())
    const local = url.protocol === 'http:' && ['localhost', '127.0.0.1'].includes(url.hostname)
    return url.protocol === 'https:' || local ? url.href : null
  } catch { return null }
}

/** Returns a client that has proven it serves the expected chain. A custom server is used alone, for privacy. */
export async function connect(network: Network, custom?: string): Promise<PublicClient> {
  const urls = custom ? [custom] : network.rpc
  const id = `${network.id} ${urls.join(' ')}`
  let entry = cache.get(id)
  if (!entry) {
    const chain = defineChain({
      id: network.chainId, name: network.name, nativeCurrency: network.native, rpcUrls: { default: { http: urls } }, contracts: { multicall3: { address: MULTICALL } },
    })
    const client = createPublicClient({ chain, transport: fallback(urls.map((u) => http(u, { timeout: 12_000, retryCount: 1 })), { retryCount: 0 }) }) as PublicClient
    cache.set(id, (entry = { client }))
  }
  const { client } = entry
  entry.checked ??= client.request({ method: 'eth_chainId' }).then((hex) => {
    if (Number(hex) !== network.chainId) throw new WrongChain(`Expected chain ${network.chainId}, got ${Number(hex)}`)
  })
  try { await entry.checked } catch (e) { cache.delete(id); throw e }
  return client
}
