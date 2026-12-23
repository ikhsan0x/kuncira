// One TRON network through the HTTP interface of its nodes.
import { decodeAbiParameters, encodeAbiParameters, type Hex, hexToBigInt, hexToBytes, hexToString } from 'viem'
import type { Network, Token } from '../networks'
import { WrongNetwork } from '../endpoint'
import { type Json, Servers, serversFor, whole } from '../servers'
import { describeToken } from '../token-info'
import { type Address, type Chain, type Holding, type Outcome, type Prepared, Refused, TransferError, type TransferRequest } from '../types'
import { toEvm } from './address'
import { readHistory } from './history'
import { attachSignature, decodeTransaction, encodeTransaction, transferCall } from './transaction'

/** Long enough to check an address with care. A transaction that never arrived is given up some time after that. */
const LIFETIME = 10 * 60_000
/** Far above any token transfer. A server that asks for more is broken or dishonest. */
const MAX_FEE_LIMIT = 500_000_000n
/** What a node adds to the size of a transaction for its result. */
const RESULT_SIZE = 64n

const object = (value: unknown): Json => (value && typeof value === 'object' ? (value as Json) : {})
const readable = (text: string) => (/^([0-9a-f]{2})+$/i.test(text) ? hexToString(`0x${text}`) : text)

/** The last four bytes of the first block's ID are the chain ID, so that block proves which network this is. */
export const tronServers = (network: Network, url?: string) => {
  const urls = url ? [url] : network.rpc
  return serversFor(network.id, urls, () => new Servers(urls, async (ask) => {
    const { blockID } = await ask('/wallet/getblockbynum', { num: 0 })
    if (typeof blockID !== 'string' || !blockID.endsWith(network.chainId.toString(16).padStart(8, '0'))) throw new WrongNetwork(`Not ${network.name}`)
  }, (answer) => answer.Error))
}

export function openTron(network: Network, servers: Servers, history?: Servers): Chain {
  /** Runs a call without sending it. Null when the contract refuses, or when there is no contract. */
  async function call(owner: Address, contract: Address, signature: string, parameter: Hex = '0x') {
    const answer = await servers.ask('/wallet/triggerconstantcontract', { owner_address: owner, contract_address: contract, function_selector: signature, parameter: parameter.slice(2), visible: true })
    const { result, message } = object(answer.result)
    const data = Array.isArray(answer.constant_result) ? answer.constant_result[0] : undefined
    if (result !== true || message || typeof data !== 'string') return null
    return { data: `0x${data}` as Hex, energy: whole(answer.energy_used) }
  }
  const account = async (address: Address) => {
    const answer = await servers.ask('/wallet/getaccount', { address, visible: true })
    if (answer.address !== undefined && answer.address !== address) throw new Error('The server answered for another account')
    // An address that never received TRX has no account yet, and the answer is empty.
    return { active: answer.address !== undefined, contract: answer.type === 'Contract', balance: answer.balance }
  }
  const balanceOf = async (owner: Address, token: Address) => {
    const answer = await call(owner, token, 'balanceOf(address)', encodeAbiParameters([{ type: 'address' }], [toEvm(owner)]))
    return answer?.data.length === 66 ? hexToBigInt(answer.data) : null
  }

  async function prepare({ from, to, holding, native, amount }: TransferRequest): Promise<Prepared> {
    const isNative = holding.asset === 'native'
    if (!isNative && to === holding.asset) throw new TransferError('token-contract')
    if (isNative && to === from) throw new TransferError('self') // the network refuses it
    let value = amount === 'all' ? holding.balance : amount
    if (value <= 0n) throw new TransferError('amount')
    if (value > holding.balance) throw new TransferError('balance')
    if (native.balance === 0n) throw new TransferError('gas')

    const [head, resources, parameters, target, run, had] = await Promise.all([
      servers.ask('/wallet/getblock', { detail: false }),
      servers.ask('/wallet/getaccountresource', { address: from, visible: true }),
      servers.ask('/wallet/getchainparameters', {}),
      isNative ? account(to) : null,
      isNative ? null : call(from, holding.asset, 'transfer(address,uint256)', `0x${transferCall(to, value).slice(10)}`),
      isNative ? null : balanceOf(to, holding.asset),
    ])
    if (target?.contract) throw new TransferError('contract')
    if (!isNative && !run) throw new TransferError('rejected')
    const price = (key: string) => {
      const entry = (Array.isArray(parameters.chainParameter) ? parameters.chainParameter : []).map(object).find((p) => p.key === key)
      if (!entry) throw new Error(`${key} is missing`)
      return whole(entry.value)
    }
    const id = String(head.blockID)
    const block = object(object(head.block_header).raw_data)
    if (!/^[0-9a-f]{64}$/.test(id) || BigInt(`0x${id.slice(0, 16)}`) !== whole(block.number)) throw new Error('The block makes no sense')

    // The most that energy can cost, also when a contract got a little more expensive since the last block.
    const energy = ((run?.energy ?? 0n) * 11n) / 10n
    const feeLimit = energy * price('getEnergyFee')
    if (feeLimit > MAX_FEE_LIMIT) throw new TransferError('rejected')
    const build = (amount: bigint) => encodeTransaction({
      blockNumber: hexToBytes(`0x${id.slice(12, 16)}`), blockHash: hexToBytes(`0x${id.slice(16, 32)}`),
      expiration: whole(block.timestamp) + BigInt(LIFETIME), timestamp: BigInt(Date.now()), feeLimit, owner: from, transfer: { to, asset: holding.asset, amount },
    })
    const left = (limit: string, used: string) => { const n = whole(resources[limit]) - whole(resources[used]); return n > 0n ? n : 0n }
    const [staked, free] = [left('NetLimit', 'NetUsed'), left('freeNetLimit', 'freeNetUsed')]
    const size = BigInt(attachSignature(build(value), `0x${'00'.repeat(65)}`).length / 2 - 1) + RESULT_SIZE
    // Bandwidth is free up to a daily limit, but never for the transfer that activates an address.
    const activation = isNative && !target?.active
    const bandwidth = staked >= size ? 0n : activation ? price('getCreateAccountFee') : free >= size ? 0n : size * price('getTransactionFee')
    const missing = energy - left('EnergyLimit', 'EnergyUsed')
    const maxFee = bandwidth + (missing > 0n ? missing * price('getEnergyFee') : 0n) + (activation ? price('getCreateNewAccountFeeInSystemContract') : 0n)
    if (isNative && amount === 'all') value = holding.balance - maxFee
    if (value <= 0n || (isNative ? value + maxFee : maxFee) > native.balance) throw new TransferError('gas')

    const unsigned = build(value)
    const { transfer, owner, expiration } = decodeTransaction(unsigned)
    if (owner !== from || transfer.to !== to || transfer.amount !== value || transfer.asset !== holding.asset) throw new Error('The transaction does not match the request')
    return { unsigned, transfer, maxFee, expires: Number(expiration), stale: Date.now() + LIFETIME, notes: activation ? ['activation'] : had === 0n ? ['first-token'] : [] }
  }

  return {
    async holdings(owner, custom) {
      const tokens: Token[] = [...network.tokens, ...custom]
      const [mine, ...balances] = await Promise.all([account(owner), ...tokens.map((t) => balanceOf(owner, t.address))])
      return [
        { network, asset: 'native', symbol: network.native.symbol, name: network.native.name, decimals: network.native.decimals, balance: whole(mine.balance), price: null },
        ...tokens.map((t, i): Holding => {
          const balance = balances[i] ?? null
          if (balance === null && !t.custom) throw new Error(`${t.symbol} could not be read`)
          return { network, asset: t.address, symbol: t.symbol, name: t.name, decimals: t.decimals, balance: balance ?? 0n, price: null, custom: t.custom }
        }),
      ]
    },
    async lookup(contract) {
      const [symbol, name, decimals, supply] = await Promise.all(['symbol()', 'name()', 'decimals()', 'totalSupply()'].map((f) => call(contract, contract, f)))
      if (!symbol || decimals?.data.length !== 66 || supply?.data.length !== 66) return null
      const text = (data?: Hex) => { try { return data ? decodeAbiParameters([{ type: 'string' }], data)[0] : '' } catch { return '' } }
      return describeToken(network, contract, text(symbol.data), text(name?.data), Number(hexToBigInt(decimals.data)))
    },
    prepare,
    async broadcast(signed) {
      const verdicts = (await servers.askEach('/wallet/broadcasthex', { transaction: signed.slice(2) })).map((answer) => {
        if (answer instanceof Error) return answer
        const code = String(answer.code ?? '')
        if (answer.result === true || code === 'SUCCESS' || code === 'DUP_TRANSACTION_ERROR') return null
        const text = `${code} ${readable(String(answer.message ?? ''))}`.trim().slice(0, 160)
        // These mean that the node checked the transaction. Anything else is a problem of the node.
        return /^(SIGERROR|CONTRACT_VALIDATE_ERROR|CONTRACT_EXE_ERROR|BANDWITH_ERROR|TAPOS_ERROR|TOO_BIG_TRANSACTION_ERROR|TRANSACTION_EXPIRATION_ERROR)$/.test(code) ? new Refused(text) : new Error(text)
      })
      // It is refused only when every server refuses, because one that failed may still have passed it on.
      if (verdicts.some((v) => v === null)) return
      throw verdicts.find((v) => !(v instanceof Refused)) ?? verdicts[0]!
    },
    async outcome({ hash, expires }): Promise<Outcome> {
      // Both clocks must have passed the end that is written in the transaction, because a server could hold it back and lie about the time.
      // Ask for the block first: whatever it holds must then be part of the second answer.
      const head = expires && Date.now() > expires + LIFETIME ? await servers.ask('/wallet/getblock', { detail: false }) : null
      const info = await servers.ask('/wallet/gettransactioninfobyid', { value: hash })
      if (info.id === hash) {
        const receipt = object(info.receipt)
        return { status: info.result === 'FAILED' || (receipt.result ?? 'SUCCESS') !== 'SUCCESS' ? 'failed' : 'success', fee: whole(info.fee) }
      }
      const time = head && whole(object(object(head.block_header).raw_data).timestamp)
      return expires && time && time > BigInt(expires + LIFETIME) ? { status: 'failed', fee: 0n } : { status: 'pending' }
    },
    history: history && ((owner, custom) => readHistory(history, network, owner, custom)),
  }
}
