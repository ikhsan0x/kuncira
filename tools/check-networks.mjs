// Online check: compares shared/networks.json with what each chain and each RPC server really answers.
import { readFileSync } from 'node:fs'
import { getBase58Encoder, getProgramDerivedAddress } from '@solana/kit'
import { Address, beginCell, Cell, external, storeMessage } from '@ton/core'
import { createPublicClient, erc20Abi, http, parseAbi } from 'viem'

const metadata = 'metaqbxxUerdq28cj1RbAWkYQm3ybzjb6a8bt518x1s'

const { networks, multicall3 } = JSON.parse(readFileSync(new URL('../shared/networks.json', import.meta.url), 'utf8'))
const feedAbi = parseAbi(['function description() view returns (string)', 'function decimals() view returns (uint8)', 'function latestRoundData() view returns (uint80, int256, uint256, uint256, uint80)'])
const oracleAbi = parseAbi(['function getL1FeeUpperBound(uint256) view returns (uint256)'])
/** Where Solana keeps the name of a token. */
const metadataAccount = async (mint) => (await getProgramDerivedAddress({ programAddress: metadata, seeds: ['metadata', getBase58Encoder().encode(metadata), getBase58Encoder().encode(mint)] }))[0]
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
  // Prices of coins from other families are read on an EVM network too.
  const priced = networks.flatMap((n) => [n.native.usdFeed, ...n.tokens.map((t) => t.usdFeed)].filter((f) => f && (f.network ?? n.id) === network.id))
  for (const feed of [...new Map(priced.map((f) => [f.address, f])).values()]) {
    need((await read(feed.address, feedAbi, 'description')) === feed.description, `${network.id}: feed ${feed.address} is not ${feed.description}`)
    need((await read(feed.address, feedAbi, 'decimals')) === 8, `${network.id}: ${feed.description} decimals`)
    const [, price, , updatedAt] = await read(feed.address, feedAbi, 'latestRoundData')
    need(price > 0n && Date.now() / 1000 - Number(updatedAt) < feed.maxAgeSeconds, `${network.id}: ${feed.description} is stale`)
  }
}
/** TRON nodes speak plain HTTP, and the first block proves which network they are on. */
async function tron(network, url) {
  const ask = async (path, body) => {
    const res = await fetch(url + path, { method: body ? 'POST' : 'GET', signal: AbortSignal.timeout(15000), headers: { 'content-type': 'application/json', origin: 'https://example.org' }, body: body && JSON.stringify(body) })
    need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    return res.json()
  }
  need((await ask('/wallet/getblockbynum', { num: 0 })).blockID.endsWith(network.chainId.toString(16)), `${network.id}: ${url} answers for another chain`)
  for (const token of network.tokens) {
    const call = async (f) => (await ask('/wallet/triggerconstantcontract', { owner_address: token.address, contract_address: token.address, function_selector: f, parameter: '', visible: true })).constant_result[0]
    need(Buffer.from(await call('symbol()'), 'hex').subarray(64).toString().replace(/\0+$/, '') === token.onchainSymbol, `${network.id} ${token.symbol}: symbol differs`)
    need(parseInt(await call('decimals()'), 16) === token.decimals, `${network.id} ${token.symbol}: decimals differ`)
  }
}
/** Lists transfers. Without an API key this server pauses after a few questions, so ask once. */
async function tronHistory(network, url) {
  const res = await fetch(`${url}/v1/accounts/${network.tokens[0].address}/transactions/trc20?limit=1`, { signal: AbortSignal.timeout(15000), headers: { origin: 'https://example.org' } })
  need(res.ok && Array.isArray((await res.json()).data), `${network.id}: ${url} has no history`)
}
/** Solana nodes speak JSON-RPC over one address. Every method that the apps need must work without a key. */
async function solana(network, url) {
  const ask = async (method, ...params) => {
    const res = await fetch(url, { method: 'POST', signal: AbortSignal.timeout(15000), headers: { 'content-type': 'application/json', origin: 'https://example.org' }, body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }) })
    need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
    const { result, error } = await res.json()
    if (error) throw new Error(`${method}: ${error.message}`)
    return result
  }
  need((await ask('getGenesisHash')) === network.genesis, `${network.id}: ${url} answers for another chain`)
  const confirmed = { commitment: 'confirmed' }
  await Promise.all([ask('getLatestBlockhash', confirmed), ask('getBlockHeight', confirmed), ask('getMinimumBalanceForRentExemption', 0), ask('getRecentPrioritizationFees', []), ask('getSignatureStatuses', ['1'.repeat(64)], { searchTransactionHistory: true }), ask('getSignaturesForAddress', network.tokens[0].address, { limit: 1 })])
  const { value } = await ask('getMultipleAccounts', (await Promise.all(network.tokens.map(async (t) => [t.address, await metadataAccount(t.address)]))).flat(), { encoding: 'jsonParsed' })
  network.tokens.forEach((token, i) => {
    const [mint, details] = [value[i * 2], value[i * 2 + 1]]
    need(mint?.data.parsed.info.decimals === token.decimals, `${network.id} ${token.symbol}: decimals differ`)
    if (!details && network.testnet) return // test tokens have no name
    const text = Buffer.from(details?.data[0] ?? '', 'base64').subarray(65).toString('latin1').replace(/[^ -~]/g, '')
    need(text.includes(token.onchainSymbol), `${network.id} ${token.symbol}: symbol differs`)
  })
}
/** Bitcoin has no interface that wallets share, so the apps use those of block explorers: Esplora, or Blockbook, whose addresses end with /v2. */
async function bitcoin(network, url) {
  const book = url.endsWith('/v2')
  const ask = async (path, body, again = 5) => {
    const res = await fetch(url + path, { method: body ? 'POST' : 'GET', signal: AbortSignal.timeout(15000), headers: { origin: 'https://example.org' }, body })
    if (res.status === 429 && again) { await later(1500); return ask(path, body, again - 1) }
    need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
    return { status: res.status, text: (await res.text()).trim() }
  }
  const json = async (path) => JSON.parse((await ask(path)).text)
  const genesis = book ? (await json('/block-index/0')).blockHash : (await ask('/block-height/0')).text
  need(genesis === network.genesis && genesis.endsWith(network.chainId.toString(16)), `${network.id}: ${url} answers for another chain`)
  if (book) need(Number((await json('/estimatefee/6')).result) > 0 && (await json('')).blockbook.bestHeight > 0, `${network.id}: ${url} has no fees or no height`)
  else {
    const fees = await ask('/fee-estimates')
    const known = fees.status === 404 ? await json('/v1/fees/recommended') : JSON.parse(fees.text)
    need((fees.status === 404 ? ['fastestFee', 'hourFee', 'economyFee'] : ['2', '6', '144']).every((n) => known[n] > 0), `${network.id}: ${url} has no fees`)
    need(Number((await ask('/blocks/tip/height')).text) > 0, `${network.id}: ${url} has no height`)
  }
  // The first payment of every chain is in its first block after the genesis block.
  const block = book ? (await json('/block-index/1')).blockHash : (await ask('/block-height/1')).text
  const id = book ? (await json(`/block/${block}`)).txs[0].txid : (await json(`/block/${block}/txids`))[0]
  const found = await json(`/tx/${id}`)
  need(found.vout.length > 0 && (book ? found.confirmations > 0 && found.blockHeight === 1 : found.status.confirmed) && /^[0-9a-f]+$/.test(book ? found.hex : (await ask(`/tx/${id}/hex`)).text), `${network.id}: ${url} cannot show a transaction`)
  const missing = await ask(`/tx/${'ab'.repeat(32)}`)
  need(book ? missing.status === 400 && missing.text.includes('not found') : missing.status === 404, `${network.id}: ${url} knows a transaction that does not exist`)
  if (book) { const list = await json(`/address/${found.vout[0].addresses[0]}?details=txs&pageSize=25&page=1`); need(list.txs > 0 && list.transactions.length > 0 && list.totalPages > 0, `${network.id}: ${url} cannot list transactions`) }
  const { status: refused, text } = await ask(book ? '/sendtx/' : '/tx', '0200')
  need(refused === 400 && text.includes('-22'), `${network.id}: ${url} does not explain a refusal`)
}
/** Three services with three languages. Together they show an address, know every transaction, and pass new ones on. */
async function dogecoin(network, url) {
  const [busy, code] = [url.includes('blockcypher'), network.testnet ? 'DOGETEST' : 'DOGE']
  const ask = async (path, body, again = 4) => {
    const res = await fetch(url + path, { method: body ? 'POST' : 'GET', signal: AbortSignal.timeout(15000), headers: { origin: 'https://example.org' }, body: body && JSON.stringify(body) })
    // BlockCypher allows a hundred questions an hour. When they are used up, it still proves that it is there.
    if (res.status === 429 && again) { await later(1200); return ask(path, body, again - 1) }
    need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
    return { status: res.status, answer: await res.json() }
  }
  if (url.includes('sochain')) {
    const { answer: { data: { block_count: height } } } = await ask(`/network_info/${code}`)
    need(height > 6_000_000, `${network.id}: ${url} has no blocks`)
    const { answer: { data: block } } = await ask(`/block/${code}/${height - 5}`)
    const { answer: { data: t } } = await ask(`/transaction/${code}/${block.transactions?.[0]?.hash ?? block.txs?.[0] ?? block.transactions?.[0]}`)
    const { address } = t.outputs.find((o) => o.address)
    const [balance, unspent, list] = [await ask(`/balance/${code}/${address}`), await ask(`/unspent_outputs/${code}/${address}/1`), await ask(`/transactions/${code}/${address}/1`)]
    need(/^\d+\.\d{8}$/.test(balance.answer.data.confirmed) && unspent.answer.data.outputs.length > 0 && list.answer.data.transactions.length > 0 && t.confirmations > 0, `${network.id}: ${url} cannot show an address`)
    need((await ask(`/transaction/${code}/${'ab'.repeat(32)}`)).status === 404, `${network.id}: ${url} knows a transaction that does not exist`)
  } else if (busy) {
    const { status, answer } = await ask('/blocks/0?limit=1')
    if (status === 429) return console.log(`note: ${network.id}: ${url} allows no more questions this hour`)
    need(answer.hash === network.genesis, `${network.id}: ${url} answers for another chain`)
  } else {
    const rpc = async (method, ...params) => (await ask('', { jsonrpc: '1.0', id: 1, method, params })).answer
    need((await rpc('getblockhash', 0)).result === network.genesis && network.genesis.endsWith(network.chainId.toString(16)), `${network.id}: ${url} answers for another chain`)
    need((await rpc('getblockcount')).result > 6_000_000 && typeof (await rpc('estimatesmartfee', 5)).result.feerate === 'number', `${network.id}: ${url} has no height or fee`)
    need((await rpc('getrawtransaction', 'ab'.repeat(32))).error.code === -5 && (await rpc('sendrawtransaction', '0200')).error.code === -22, `${network.id}: ${url} does not explain a refusal`)
  }
}
async function xrp(network, url) {
  const ask = async (method, params = {}) => {
    const res = await fetch(url, { method: 'POST', signal: AbortSignal.timeout(15000), headers: { origin: 'https://example.org' }, body: JSON.stringify({ method, params: [params] }) })
    need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
    return (await res.json()).result
  }
  const { state } = await ask('server_state')
  need((state.network_id ?? (state.validated_ledger.seq > 100_000_000 ? 0 : undefined)) === (network.testnet ? 1 : 0) && state.validated_ledger.reserve_base > 0 && state.validated_ledger.reserve_inc > 0, `${network.id}: ${url} answers for another chain`)
  // A payment that is never sent, from an account that everybody knows.
  const Account = network.testnet ? 'rPT1Sjq2YGrBMTttX4GZHjKu9dyfzbpAYe' : 'rEb8TK3gBgk5auZkwc6sHnwrGVJH8DuaLh'
  const test = await ask('simulate', { tx_json: { TransactionType: 'Payment', Account, Destination: 'rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh', DestinationTag: 1, Amount: '1000000' } })
  need(test.engine_result === 'tesSUCCESS', `${network.id}: ${url} cannot try a payment: ${test.engine_result ?? test.error}`)
  // The test network's server keeps only about an hour, in which this account may have done nothing.
  const { transactions } = await ask('account_tx', { account: Account, limit: 2 })
  need(Number((await ask('fee')).drops.open_ledger_fee) >= 10 && Array.isArray(transactions) && (network.testnet || transactions.length > 0), `${network.id}: ${url} has no fee or no history`)
  need((await ask('tx', { transaction: 'AB'.repeat(32) })).error === 'txnNotFound' && (await ask('submit', { tx_blob: '1200' })).error === 'invalidTransaction', `${network.id}: ${url} does not explain a refusal`)
}
async function sui(network, url) {
  const ask = async (query, variables = {}) => {
    const res = await fetch(url, { method: 'POST', signal: AbortSignal.timeout(20000), headers: { origin: 'https://example.org', 'content-type': 'application/json' }, body: JSON.stringify({ query, variables }) })
    need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
    return res.json()
  }
  const { data } = await ask('query($c: String!) { chainIdentifier epoch { epochId startTimestamp referenceGasPrice } coinMetadata(coinType: $c) { symbol decimals } }', { c: network.tokens[0].address })
  need(data.chainIdentifier === network.genesis && Number(data.epoch.referenceGasPrice) > 0, `${network.id}: ${url} answers for another chain`)
  need(data.coinMetadata.symbol === network.tokens[0].onchainSymbol && data.coinMetadata.decimals === network.tokens[0].decimals, `${network.id}: ${network.tokens[0].symbol} is another token`)
  // The second transfer of the test vectors comes from an address without money, so it must be refused, and the reason must be clear.
  const { transactions: [, first] } = JSON.parse(readFileSync(new URL('../shared/test-vectors/sui.json', import.meta.url), 'utf8'))
  const refused = await ask('mutation($t: Base64!, $s: [Base64!]!) { executeTransaction(transactionDataBcs: $t, signatures: $s) { effects { status } } }', { t: first.unsigned, s: [first.signature] })
  need(refused.errors?.[0].extensions.code === 'BAD_USER_INPUT', `${network.id}: ${url} does not explain a refusal: ${JSON.stringify(refused).slice(0, 200)}`)
  const known = await ask('query($a: SuiAddress!) { address(address: $a) { balance(coinType: "0x2::sui::SUI") { totalBalance coinBalance addressBalance } objects(first: 1, filter: { type: "0x2::coin::Coin<0x2::sui::SUI>" }) { nodes { version digest contents { json } } } } transactions(last: 1, filter: { affectedAddress: $a }) { nodes { digest effects { status timestamp gasEffects { gasSummary { computationCost storageCost storageRebate } } balanceChanges { nodes { amount } } } } } }', { a: first.order.sender })
  need(/^\d+$/.test(known.data?.address.balance.addressBalance) && Array.isArray(known.data.transactions.nodes), `${network.id}: ${url} cannot show an address`)
}
/** The free servers of TON speak two languages, and allow about one question per second. */
async function ton(network, url) {
  const other = new URL(url).hostname.endsWith('tonapi.io')
  let free = 0
  const ask = async (path, body, again = 3) => {
    await later(Math.max(0, free - Date.now())); free = Date.now() + 1300
    const res = await fetch(url + path, { method: body ? 'POST' : 'GET', signal: AbortSignal.timeout(15000), headers: { origin: 'https://example.org', ...(body ? { 'content-type': 'application/json' } : {}) }, body: body && JSON.stringify(body) })
    need(['*', 'https://example.org'].includes(res.headers.get('access-control-allow-origin')), `${network.id}: ${url} blocks browsers`)
    if (res.status === 429 && again) { await later(3000); return ask(path, body, again - 1) }
    return { status: res.status, answer: await res.json() }
  }
  if (other) need(((await ask('/v2/blockchain/masterchain-head')).answer.global_id >>> 0) === network.chainId, `${network.id}: ${url} answers for another chain`)
  else need((await ask('/getMasterchainInfo')).answer.result?.init.root_hash === network.genesis, `${network.id}: ${url} answers for another chain`)
  // An order for a wallet that does not exist, to see how the server refuses.
  const nobody = Address.parseRaw(`0:${'12'.repeat(32)}`)
  const boc = beginCell().store(storeMessage(external({ to: nobody, body: beginCell().storeUint(1, 32).endCell() }))).endCell().toBoc().toString('base64')
  const refusal = await ask(other ? '/v2/blockchain/message' : '/sendBoc', { boc })
  need([406, 500].includes(refusal.status) && /cannot apply external message/.test(refusal.answer.error), `${network.id}: ${url} does not explain a refusal`)
  for (const token of network.tokens) {
    const about = (await ask(other ? `/v2/jettons/${token.address}` : `/getTokenData?address=${token.address}`)).answer
    const { symbol, decimals } = other ? about.metadata : about.result.jetton_content.data
    need(Number(decimals) === token.decimals, `${network.id} ${token.symbol}: decimals differ`)
    if (other) need(symbol === token.onchainSymbol && about.verification === 'whitelist', `${network.id} ${token.symbol}: symbol differs`)
    else {
      const code = Cell.fromBase64(about.result.jetton_wallet_code)
      need(token.program.endsWith(`:${code.hash().toString('hex')}:${code.depth()}`), `${network.id} ${token.symbol}: its accounts have other code`)
    }
  }
}
const evm = networks.filter((n) => n.family === 'evm')
const later = (ms) => new Promise((r) => setTimeout(r, ms))
await Promise.all([...networks.filter((n) => n.family === 'tron').flatMap((n) => [
  ...n.rpc.map((url) => tron(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`))),
  ...n.history.map((url) => later(7000).then(() => tronHistory(n, url)).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`))),
]), ...networks.filter((n) => n.family === 'solana').flatMap((n) => n.rpc.map((url) => solana(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`)))), ...networks.filter((n) => /^(bitcoin|litecoin)/.test(n.family)).flatMap((n) => n.rpc.map((url) => bitcoin(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`)))), ...networks.filter((n) => n.family.startsWith('sui')).flatMap((n) => n.rpc.map((url) => sui(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`)))), ...networks.filter((n) => n.family.startsWith('xrp')).flatMap((n) => n.rpc.map((url) => xrp(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`)))), ...networks.filter((n) => n.family.startsWith('dogecoin')).flatMap((n) => [...new Set([...n.rpc, ...n.history])].map((url) => dogecoin(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`)))), ...networks.filter((n) => n.family.startsWith('ton')).flatMap((n) => n.rpc.map((url) => ton(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message}`)))), ...evm.flatMap((n) => [
  ...n.rpc.map((url) => rpcServer(n, url).catch((e) => problems.push(`${n.id}: ${url} ${e.message.split('\n')[0]}`))),
  contracts(n, n.rpc[0]).catch((e) => problems.push(`${n.id}: ${e.shortMessage ?? e.message}`)),
])])
for (const p of problems) console.error('problem: ' + p)
console.log(problems.length ? `networks: ${problems.length} problems` : `networks: ${networks.length} match the live chains`)
process.exit(problems.length ? 1 : 0)
