// A stand-in for TRON nodes. It checks signatures, blocks and fees like a real one, and keeps balances in memory.
import { bytesToHex, type Hex, hexToBytes, recoverAddress, sha256 } from 'viem'
import { bytesOf, decodeFields } from '../src/lib/chain/protobuf.ts'
import { fromEvm } from '../src/lib/chain/tron/address.ts'
import { decodeTransaction } from '../src/lib/chain/tron/transaction.ts'
import data from '../../shared/networks.json' with { type: 'json' }

const GENESIS: Record<string, string> = { tron: '2b6653dc', nile: 'cd8690dc' }
const word = (n: bigint) => n.toString(16).padStart(64, '0')
const text = (s: string) => word(32n) + word(BigInt(s.length)) + Buffer.from(s).toString('hex').padEnd(64, '0')
const USDT = data.networks.find((n) => n.id === 'tron')!.tokens[0]!.address
type Row = { hash: string; from: string; to: string; asset: string; amount: bigint; time: number }

export class TronNode {
  coins = new Map<string, bigint>()
  tokens = new Map<string, bigint>()
  known = new Map<string, { id: string; fee?: number; receipt: Record<string, unknown>; result?: string }>()
  rows: Row[] = []
  /** Leaves transactions out of blocks, as during congestion. */
  slow = false
  #block = 89_000_000

  #id = (number: number) => number.toString(16).padStart(16, '0') + sha256(`0x${number.toString(16).padStart(8, '0')}`).slice(18)

  async answer(network: string, url: URL, post: string): Promise<unknown> {
    const body = JSON.parse(post || '{}') as Record<string, string>
    const history = /^\/v1\/accounts\/(\w+)\/transactions(\/trc20)?$/.exec(url.pathname)
    if (history) return { data: this.rows.filter((r) => (r.asset === 'native') === !history[2] && [r.from, r.to].includes(history[1]!)).map((r) => ({ transaction_id: r.hash, block_timestamp: r.time, from: r.from, to: r.to, type: 'Transfer', value: String(r.amount), token_info: { address: r.asset } })) }
    switch (url.pathname) {
      case '/wallet/getblockbynum': return { blockID: '0'.repeat(56) + GENESIS[network] }
      case '/wallet/getblock': { const number = ++this.#block; return { blockID: this.#id(number), block_header: { raw_data: { number, timestamp: Date.now() } } } }
      case '/wallet/getaccount': { const balance = this.coins.get(body.address!); return balance === undefined ? {} : { address: body.address, ...(balance ? { balance: Number(balance) } : {}) } }
      case '/wallet/getaccountresource': return this.coins.has(body.address!) ? { freeNetLimit: 600 } : {}
      case '/wallet/getchainparameters': return { chainParameter: Object.entries({ getEnergyFee: 100, getTransactionFee: 1000, getCreateAccountFee: 100_000, getCreateNewAccountFeeInSystemContract: 1_000_000 }).map(([key, value]) => ({ key, value })) }
      case '/wallet/gettransactioninfobyid': return (!this.slow && this.known.get(body.value!)) || {}
      case '/wallet/triggerconstantcontract': return this.#call(body)
      case '/wallet/broadcasthex': return this.#take(`0x${body.transaction}`).catch((e: Error) => ({ code: 'CONTRACT_VALIDATE_ERROR', message: Buffer.from(e.message).toString('hex') }))
    }
    return { Error: `unknown ${url.pathname}` }
  }
  #call(body: Record<string, string>) {
    const { contract_address: contract, function_selector: name, parameter = '', owner_address: owner } = body
    if (contract !== USDT) return { result: { code: 'CONTRACT_VALIDATE_ERROR', message: 'Smart contract is not exist.' } }
    const holder = parameter && fromEvm(`0x${parameter.slice(24, 64)}`)
    if (name === 'transfer(address,uint256)' && BigInt(`0x${parameter.slice(64)}`) > (this.tokens.get(owner!) ?? 0n)) return { result: { result: true, message: 'REVERT opcode executed' }, constant_result: [''], energy_used: 8624 }
    const result: Record<string, string> = { 'balanceOf(address)': word(this.tokens.get(holder) ?? 0n), 'transfer(address,uint256)': word(0n), 'symbol()': text('USDT'), 'name()': text('Tether USD'), 'decimals()': word(6n), 'totalSupply()': word(1n) }
    return { result: { result: true }, constant_result: [result[name!]], energy_used: this.#energy(holder) }
  }
  #energy = (holder: string) => (this.tokens.get(holder) ? 64_285 : 130_285)

  async #take(signed: Hex) {
    const parts = decodeFields(hexToBytes(signed))
    const raw = bytesToHex(bytesOf(parts, 1))
    const { owner, transfer: { to, asset, amount }, expiration, feeLimit, blockNumber, blockHash } = decodeTransaction(raw)
    const hash = sha256(raw).slice(2)
    if (this.known.has(hash)) return { code: 'DUP_TRANSACTION_ERROR' }
    const block = Number(BigInt(bytesToHex(blockNumber))) | (this.#block & ~0xffff)
    if (this.#id(block).slice(16, 32) !== bytesToHex(blockHash).slice(2)) throw new Error('unknown block')
    if (expiration <= BigInt(Date.now()) || expiration > BigInt(Date.now() + 86_400_000)) throw new Error('expired')
    if (fromEvm(await recoverAddress({ hash: sha256(raw), signature: bytesToHex(bytesOf(parts, 2)) })) !== owner) throw new Error('wrong signature')
    const balance = this.coins.get(owner) ?? 0n
    let fee = 0n
    let result = 'SUCCESS'
    if (asset === 'native') {
      if (!this.coins.has(to)) fee = 1_100_000n
      if (balance < amount + fee) throw new Error('balance is not sufficient')
      this.coins.set(to, (this.coins.get(to) ?? 0n) + amount)
      this.coins.set(owner, balance - amount - fee)
    } else {
      fee = BigInt(this.#energy(to)) * 100n
      if (balance < fee) throw new Error('not enough energy')
      if (fee > feeLimit) { fee = feeLimit; result = 'OUT_OF_ENERGY' } else {
        this.tokens.set(owner, (this.tokens.get(owner) ?? 0n) - amount)
        this.tokens.set(to, (this.tokens.get(to) ?? 0n) + amount)
      }
      this.coins.set(owner, balance - fee)
    }
    this.known.set(hash, { id: hash, fee: Number(fee), receipt: { result }, ...(result === 'SUCCESS' ? {} : { result: 'FAILED' }) })
    return { result: true, code: 'SUCCESS', txid: hash }
  }
}
export { USDT }
