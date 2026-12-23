import { createPublicClient, defineChain, fallback, http, type PublicClient } from 'viem'
import { MULTICALL, type Network } from '../networks'
import { WrongNetwork } from '../endpoint'

/** `client` asks the servers one after another, and `each` holds every server on its own. */
export type Connection = { client: PublicClient; each: PublicClient[] }
type Entry = Connection & { checked?: Promise<void> }
const cache = new Map<string, Entry>()

/** Connects to a network that has proven to be the expected chain. A custom server is used alone, for privacy. */
export async function connect(network: Network, custom?: string): Promise<Connection> {
  const urls = custom ? [custom] : network.rpc
  const id = `${network.id} ${urls.join(' ')}`
  let entry = cache.get(id)
  if (!entry) {
    const chain = defineChain({
      id: network.chainId, name: network.name, nativeCurrency: network.native, rpcUrls: { default: { http: urls } }, contracts: { multicall3: { address: MULTICALL } },
    })
    const transports = urls.map((u) => http(u, { timeout: 12_000, retryCount: 1 }))
    const client = createPublicClient({ chain, transport: fallback(transports, { retryCount: 0 }) }) as PublicClient
    cache.set(id, (entry = { client, each: transports.map((transport) => createPublicClient({ chain, transport }) as PublicClient) }))
  }
  const { client } = entry
  entry.checked ??= client.request({ method: 'eth_chainId' }).then((hex) => {
    if (Number(hex) !== network.chainId) throw new WrongNetwork(`Expected chain ${network.chainId}, got ${Number(hex)}`)
  })
  try { await entry.checked } catch (e) { cache.delete(id); throw e }
  return entry
}
