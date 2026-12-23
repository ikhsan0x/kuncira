// Opens the TON test node over HTTP, for the tests of the Android app. The first part of the path names the server that is played.
// Paths that start with /test change its state.
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { Address } from '@ton/core'
import { TonNode } from './ton.ts'

let node = new TonNode()
const actions: Record<string, (p: URLSearchParams) => unknown> = {
  reset: () => { node = new TonNode() },
  fund: (p) => node.fund(p.get('owner')!, BigInt(p.get('amount')!), p.get('memo') ?? undefined),
  tokens: (p) => (p.has('amount') ? node.setTokens(p.get('owner')!, BigInt(p.get('amount')!)) : node.tokens(p.get('owner')!)),
  balance: (p) => node.balance(p.get('owner')!),
  exchange: (p) => { node.exchanges.add(Address.parse(p.get('account')!).toRawString()) },
  loses: (p) => { node.loses = p.get('on') === 'true' },
  ahead: (p) => { node.ahead = Number(p.get('seconds')) },
}
const server = createServer((request, response) => {
  let body = ''
  request.on('data', (d: Buffer) => { body += d.toString() }).on('end', async () => {
    const url = new URL(request.url ?? '/', 'http://localhost')
    const action = actions[url.pathname.replace('/test/', '')]
    const [, network, host, ...path] = url.pathname.split('/') as [string, string, string]
    // The test network is always empty.
    const answer = action ? { status: 200, body: String(await action(url.searchParams) ?? '') } : await (network === 'ton' ? node : new TonNode(network)).answer(host, `/${path.join('/')}`, url.searchParams, body || undefined)
    response.writeHead(answer.status).end(answer.body)
  })
})
server.listen(0, '127.0.0.1', () => { console.log((server.address() as AddressInfo).port) })
// The test that started this program closes its input when it is done.
process.stdin.on('end', () => process.exit(0)).resume()
