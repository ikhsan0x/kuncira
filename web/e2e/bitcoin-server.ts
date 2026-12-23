// Opens the Bitcoin and Litecoin test nodes over HTTP, for the tests of the Android app. Paths that start with /test change its state.
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { BitcoinNode, Core, type Payer } from './bitcoin.ts'

const id = process.argv[2] ?? 'bitcoin'
const program = process.env[id === 'litecoin' ? 'KUNCIRA_LITECOIN_CORE' : 'KUNCIRA_BITCOIN_CORE']
const core = program ? await Core.start(program, id === 'litecoin' ? 18601 : 18600) : undefined
let node = new BitcoinNode(id, core)
const actions: Record<string, (p: URLSearchParams) => unknown> = {
  reset: () => { node = new BitcoinNode(id, core) },
  fund: (p) => node.fund(p.get('address')!, BigInt(p.get('amount')!), p.get('confirmed') !== 'false', (p.get('payer') ?? 'other') as Payer),
  mine: (p) => node.mine(Number(p.get('blocks') ?? 1)),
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
    const [, start = '', path] = /^(\/testnet4|\/api\/v2)?(.*)$/.exec(url.pathname)!
    const post = request.method === 'POST' ? body : undefined
    const answer = action ? { status: 200, body: String(await action(url.searchParams) ?? '') }
      : start === '/api/v2' ? await node.answerBook(path!, url.searchParams, post) : await (start ? new BitcoinNode('bitcoin-testnet4') : node).answer(path!, url.searchParams, post)
    response.writeHead(answer.status).end(answer.body)
  })
})
server.listen(0, '127.0.0.1', () => { console.log((server.address() as AddressInfo).port) })
// The test that started this program closes its input when it is done.
process.stdin.on('end', async () => { await core?.stop(); process.exit(0) }).resume()
