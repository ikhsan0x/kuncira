// Online check: compares shared/networks.json with what each chain and each RPC server really answers.
import { readFileSync } from 'node:fs'
import { createPublicClient, erc20Abi, http, parseAbi } from 'viem'

const { networks, multicall3 } = JSON.parse(readFileSync(new URL('../shared/networks.json', import.meta.url), 'utf8'))
const feedAbi = parseAbi(['function description() view returns (string)', 'function decimals() view returns (uint8)', 'function latestRoundData() view returns (uint80, int256, uint256, uint256, uint80)'])
const oracleAbi = parseAbi(['function getL1FeeUpperBound(uint256) view returns (uint256)'])
const problems = []
const need = (ok, message) => { if (!ok) problems.push(message) }

async function rpcServer(network, url) {
  // Browsers need CORS, so ask the way the web app will.
  const res = await fetch(url, {
    method: 'POST', signal: AbortSignal.timeout(15000), headers: { 'content-type': 'application/json', origin: 'https://example.org' },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'eth_chainId', params: [] }),
  })
  need(Number((await res.json()).result) === network.chainId, `${network.id}: ${url} answers for another chain`)
  need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
}
async function contracts(network, url) {
  const client = createPublicClient({ transport: http(url, { timeout: 15000, retryCount: 3 }) })
  const read = (address, abi, functionName, args) => client.readContract({ address, abi, functionName, args })
  need(((await client.getCode({ address: multicall3 })) ?? '0x').length > 2, `${network.id}: multicall3 is missing`)
  if (network.l1FeeOracle) need((await read(network.l1FeeOracle, oracleAbi, 'getL1FeeUpperBound', [180n])) > 0n, `${network.id}: fee oracle`)
  for (const token of network.tokens) {
    need((await read(token.address, erc20Abi, 'symbol')) === token.onchainSymbol, `${network.id} ${token.symbol}: symbol differs`)
    need((await read(token.address, erc20Abi, 'decimals')) === token.decimals, `${network.id} ${token.symbol}: decimals differ`)
  }
  for (const feed of [network.native.usdFeed, ...network.tokens.map((t) => t.usdFeed)].filter(Boolean)) {
    need((await read(feed.address, feedAbi, 'description')) === feed.description, `${network.id}: feed ${feed.address} is not ${feed.description}`)
    need((await read(feed.address, feedAbi, 'decimals')) === 8, `${network.id}: ${feed.description} decimals`)
    const [, price, , updatedAt] = await read(feed.address, feedAbi, 'latestRoundData')
    need(price > 0n && Date.now() / 1000 - Number(updatedAt) < feed.maxAgeSeconds, `${network.id}: ${feed.description} is stale`)
  }
}
await Promise.all(networks.flatMap((n) => [
  ...n.rpc.map((url) => rpcServer(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message.split('\n')[0]}`))),
  contracts(n, n.rpc[0]).catch((e) => problems.push(`${n.id}: ${e.shortMessage ?? e.message}`)),
]))
for (const p of problems) console.error('problem: ' + p)
console.log(problems.length ? `networks: ${problems.length} problems` : `networks: ${networks.length} match the live chains`)
process.exit(problems.length ? 1 : 0)
