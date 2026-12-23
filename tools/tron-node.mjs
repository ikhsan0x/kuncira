// Starts a private TRON network for real test transfers, with mainnet's fees, a test token and a funded account. See docs/tron-node.md.
import { spawn } from 'node:child_process'
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { TronWeb } from 'tronweb'

const [java, jar, defaults] = process.argv.slice(2)
if (!defaults) { console.error('usage: node tools/tron-node.mjs <java 8> <FullNode.jar> <java-tron/framework/src/main/resources/config.conf>'); process.exit(2) }
const url = 'http://127.0.0.1:8090'
const wait = (ms) => new Promise((r) => setTimeout(r, ms))
const post = async (path, body = {}) => (await fetch(url + path, { method: 'POST', body: JSON.stringify(body) })).json()
const until = async (what, test, seconds = 100) => { for (let i = 0; i < seconds; i++) { const v = await test().catch(() => null); if (v) return v; await wait(1000) } throw new Error(`Timed out: ${what}`) }

const producer = await TronWeb.createAccount()
const bank = await TronWeb.createAccount()
const change = (text, from, to) => { if (!text.match(from)) throw new Error(`Not in the configuration: ${from}`); return text.replace(from, to) }
const rules = ['allowCreationOfContracts', 'allowMultiSign', 'allowDelegateResource', 'allowSameTokenName', 'allowTvmTransferTrc10', 'allowTvmConstantinople', 'allowTvmSolidity059', 'forbidTransferToContract', 'allowTvmIstanbul', 'allowTvmLondon', 'allowTvmCompatibleEvm', 'allowTvmShangHai']
let config = readFileSync(defaults, 'utf8')
for (const [from, to] of [
  [/\ngenesis\.block = \{[\s\S]*?\n\}\n/, `
genesis.block = {
  assets = [
    { accountName = "Zion", accountType = "AssetIssue", address = "${producer.address.base58}", balance = "99000000000000000" },
    { accountName = "Sun", accountType = "AssetIssue", address = "TXmVpin5vq5gdZsciyyjdZgKRUju4st1wM", balance = "0" },
    { accountName = "Blackhole", accountType = "AssetIssue", address = "TLsV52sRDL79HXGGm9yzwKibb6BeruhUzy", balance = "-9223372036854775808" }
  ]
  witnesses = [ { address: ${producer.address.base58}, url = "http://localhost", voteCount = 100000026 } ]
  timestamp = "0"
  parentHash = "0x${'0'.repeat(64)}"
}
`],
  [/localwitness = \[[^\]]*\]/, `localwitness = [ ${producer.privateKey} ]`],
  [/\ncommittee = \{[\s\S]*?\n\}/, `\ncommittee = {\n${rules.map((r) => `  ${r} = 1\n`).join('')}}`],
  [/seed\.node = \{[\s\S]*?\n\}/, 'seed.node = { ip.list = [] }'],
  [/(discovery = \{\s*enable = )true/, '$1false'],
  [/needSyncCheck = true/, 'needSyncCheck = false'],
  [/supportConstant = false/, 'supportConstant = true'],
  [/minParticipationRate = \d+/, 'minParticipationRate = 0'],
  [/minEffectiveConnection = \d+/, 'minEffectiveConnection = 0'],
  [/maintenanceTimeInterval = \d+/, 'maintenanceTimeInterval = 30000'],
  [/proposalExpireTime = \d+/, 'proposalExpireTime = 30000'],
]) config = change(config, from, to)
const folder = mkdtempSync(join(tmpdir(), 'kuncira-tron-'))
writeFileSync(join(folder, 'private.conf'), config)
const node = spawn(resolve(java), ['-Xmx2g', '-jar', resolve(jar), '-c', 'private.conf', '--witness'], { cwd: folder, stdio: 'ignore' })
process.on('exit', () => node.kill())
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => process.exit(0))
await until('the first block', async () => (await post('/wallet/getblock', { detail: false })).block_header?.raw_data?.number)

async function send(tron, transaction) {
  const signed = await tron.trx.sign(transaction)
  const answer = await tron.trx.sendRawTransaction(signed)
  if (!answer.result) throw new Error(`${answer.code} ${Buffer.from(answer.message ?? '', 'hex')}`)
  const info = await until('a transaction', async () => { const i = await post('/wallet/gettransactioninfobyid', { value: signed.txID }); return i.id && i })
  if (info.result === 'FAILED') throw new Error(`Failed: ${info.receipt.result}`)
  return info
}
// Mainnet's fees need a vote: activation 1 TRX, bandwidth 1000 sun, energy 100 sun.
const owner = new TronWeb({ fullHost: url, privateKey: producer.privateKey })
await send(owner, await owner.transactionBuilder.createProposal([{ key: 7, value: 1_000_000 }, { key: 3, value: 1000 }, { key: 11, value: 100 }], producer.address.base58))
await send(owner, await owner.transactionBuilder.voteProposal((await post('/wallet/listproposals')).proposals[0].proposal_id, true, producer.address.base58))
await until('the new fees', async () => (await post('/wallet/getchainparameters')).chainParameter.some((p) => p.key === 'getTransactionFee' && p.value === 1000))

// WETH9 with six decimals: code that stores name, symbol and decimals, and then returns the contract itself.
const runtime = readFileSync(new URL('../web/e2e/fixtures/weth9.hex', import.meta.url), 'utf8').trim().replace(/^0x/, '')
const text = (s) => Buffer.from(s).toString('hex').padEnd(62, '0') + (s.length * 2).toString(16).padStart(2, '0')
const store = [text('Tether USD'), text('USDT'), '6'.padStart(64, '0')].map((value, slot) => `7f${value}600${slot}55`).join('')
const short = (n) => n.toString(16).padStart(4, '0')
const bytecode = `${store}61${short(runtime.length / 2)}8061${short(store.length / 2 + 13)}6000396000f3${runtime}`
const token = TronWeb.address.fromHex((await send(owner, await owner.transactionBuilder.createSmartContract({ abi: [], bytecode, feeLimit: 1000e6, callValue: 0, userFeePercentage: 100, originEnergyLimit: 10_000_000, name: 'USDT' }, producer.address.base58))).contract_address)

await send(owner, await owner.transactionBuilder.sendTrx(bank.address.base58, 2e12, producer.address.base58))
const rich = new TronWeb({ fullHost: url, privateKey: bank.privateKey })
await send(rich, (await rich.transactionBuilder.triggerSmartContract(token, 'deposit()', { feeLimit: 100e6, callValue: 1e12 }, [], bank.address.base58)).transaction)

console.log(`export KUNCIRA_TRON_NODE=${url} KUNCIRA_TRON_KEY=0x${bank.privateKey} KUNCIRA_TRON_TOKEN=${token}`)
console.error('The network runs until this program is stopped.')
