// Opens the Solana test node over HTTP, for the tests of the Android app. Paths that start with /test change its state.
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { SolanaNode } from './solana.ts'

let node = new SolanaNode()
const actions: Record<string, (p: URLSearchParams) => unknown> = {
  reset: () => { node = new SolanaNode() },
  fund: (p) => node.fund(p.get('owner')!, BigInt(p.get('amount')!)),
  token: (p) => node.setToken(p.get('at')!, p.get('mint')!, p.get('owner')!, BigInt(p.get('amount')!)),
  balance: (p) => node.balance(p.get('owner')!),
  tokens: (p) => node.tokens(p.get('at')!) ?? 0n,
  freeze: (p) => node.freeze(p.get('at')!),
  forget: () => node.forget(),
  loses: (p) => { node.loses = p.get('on') === 'true' },
}
const server = createServer((request, response) => {
  let body = ''
  request.on('data', (d: Buffer) => { body += d.toString() }).on('end', () => {
    const url = new URL(request.url ?? '/', 'http://localhost')
    const action = actions[url.pathname.replace('/test/', '')]
    response.setHeader('content-type', 'application/json')
    response.end(action ? String(action(url.searchParams) ?? '') : JSON.stringify(node.answer(url.pathname.slice(1) || 'solana', body)))
  })
})
server.listen(0, '127.0.0.1', () => { console.log((server.address() as AddressInfo).port) })
// The test that started this program closes its input when it is done.
process.stdin.on('end', () => process.exit(0)).resume()
