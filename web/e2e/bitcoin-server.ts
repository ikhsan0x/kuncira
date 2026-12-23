// Opens the Bitcoin test node over HTTP, for the tests of the Android app. Paths that start with /test change its state.
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { BitcoinNode, Core } from './bitcoin.ts'

const program = process.env.KUNCIRA_BITCOIN_CORE
const core = program ? await Core.start(program) : undefined
let node = new BitcoinNode('bitcoin', core)
const actions: Record<string, (p: URLSearchParams) => unknown> = {
  reset: () => { node = new BitcoinNode('bitcoin', core) },
  fund: (p) => node.fund(p.get('address')!, BigInt(p.get('amount')!), p.get('confirmed') !== 'false'),
  mine: () => node.mine(),
  balance: (p) => node.balance(p.get('address')!),
  bulk: (p) => { node.bulk = p.get('on') === 'true' },
  page: (p) => { node.page = Number(p.get('size')) },
  forget: (p) => { node.kept.delete(p.get('id')!) },
}
const server = createServer((request, response) => {
  let body = ''
  request.on('data', (d: Buffer) => { body += d.toString() }).on('end', async () => {
    const url = new URL(request.url ?? '/', 'http://localhost')
    const action = actions[url.pathname.replace('/test/', '')]
    // The test network is always empty.
    const test = url.pathname.startsWith('/testnet4/')
    const answer = action ? { status: 200, body: String(await action(url.searchParams) ?? '') } : await (test ? new BitcoinNode('bitcoin-testnet4') : node).answer(test ? url.pathname.slice(9) : url.pathname, url.searchParams, request.method === 'POST' ? body : undefined)
    response.writeHead(answer.status).end(answer.body)
  })
})
server.listen(0, '127.0.0.1', () => { console.log((server.address() as AddressInfo).port) })
// The test that started this program closes its input when it is done.
process.stdin.on('end', async () => { await core?.stop(); process.exit(0) }).resume()
