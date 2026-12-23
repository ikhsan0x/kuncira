// Opens a small Sui network over HTTP, for the tests of the Android app. Paths that start with /test change its state.
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import data from '../../shared/networks.json' with { type: 'json' }
import { SUI, SuiNode } from './sui.ts'

const USDC = data.networks.find((n) => n.id === 'sui')!.tokens[0]!.address
const fresh = () => { const node = new SuiNode(); node.tokens.set(USDC, { name: 'USDC', symbol: 'USDC', decimals: 6 }); return node }
let node = fresh()
const coinOf = (p: URLSearchParams) => (p.get('coin') === 'usdc' ? USDC : p.get('coin') ?? SUI)
const actions: Record<string, (p: URLSearchParams) => unknown> = {
  reset: () => { node = fresh() },
  fund: (p) => { node.fund(p.get('address')!, BigInt(p.get('amount')!), coinOf(p), p.get('held') === 'true') },
  balance: (p) => node.balance(p.get('address')!, coinOf(p)),
  epoch: () => { node.epoch++ },
  late: () => { node.started = Date.now() - 86_000_000 },
  deny: () => { node.denied = USDC },
  token: (p) => { node.tokens.set(p.get('coin')!, { name: p.get('name')!, symbol: p.get('symbol')!, decimals: 3 }) },
  /** One object of a coin, as a server would show it. */
  object: (p) => { const c = [...node.coins.values()].find((x) => x.type === coinOf(p))!; return `"address":"${c.id}","version":${c.version},"digest":"${c.digest}"` },
}
const server = createServer((request, response) => {
  let body = ''
  request.on('data', (d: Buffer) => { body += d.toString() }).on('end', async () => {
    const url = new URL(request.url ?? '/', 'http://localhost')
    const action = actions[url.pathname.replace('/test/', '')]
    // The test network is always empty.
    const found = action ? { status: 200, body: String(await action(url.searchParams) ?? '') } : await (url.pathname.startsWith('/testnet') ? new SuiNode('sui-testnet') : node).answer(body)
    response.writeHead(found.status).end(found.body)
  })
})
server.listen(0, '127.0.0.1', () => { console.log((server.address() as AddressInfo).port) })
// The test that started this program closes its input when it is done.
process.stdin.on('end', () => process.exit(0)).resume()
