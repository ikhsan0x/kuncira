// Opens a test server of the XRP Ledger over HTTP, for the tests of the Android app. Paths that start with /test change its state.
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { answer, type Ledger, RealLedger, XrpLedger } from './xrp.ts'

const real = process.env.KUNCIRA_XRPLD ? await RealLedger.start(process.env.KUNCIRA_XRPLD) : undefined
let ledger: Ledger = real ?? new XrpLedger()
const actions: Record<string, (p: URLSearchParams) => unknown> = {
  reset: () => { ledger = real ?? new XrpLedger() },
  base: () => ledger.base,
  close: (p) => ledger.close(Number(p.get('count') ?? 1)),
  fund: (p) => ledger.fund(p.get('address')!, BigInt(p.get('amount')!)),
  balance: (p) => ledger.balance(p.get('address')!),
  exchange: () => ledger.exchange(),
}
const server = createServer((request, response) => {
  let body = ''
  request.on('data', (d: Buffer) => { body += d.toString() }).on('end', async () => {
    const url = new URL(request.url ?? '/', 'http://localhost')
    const action = actions[url.pathname.replace('/test/', '')]
    // The test network is always empty.
    const found = action ? { status: 200, body: String(await action(url.searchParams) ?? '') } : await answer(url.pathname.startsWith('/testnet') ? new XrpLedger(1) : ledger, body)
    response.writeHead(found.status).end(found.body)
  })
})
server.listen(0, '127.0.0.1', () => { console.log((server.address() as AddressInfo).port) })
// The test that started this program closes its input when it is done.
process.stdin.on('end', async () => { await real?.stop(); process.exit(0) }).resume()
