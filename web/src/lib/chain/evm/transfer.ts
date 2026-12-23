// Builds a transfer, then reads it back from its bytes. The confirmation screen only shows what was read back.
import { type Address, BaseError, decodeFunctionData, encodeFunctionData, erc20Abi, getAddress, type Hex, InsufficientFundsError, keccak256, parseAbi, parseTransaction, type PublicClient, recoverTransactionAddress, serializeTransaction } from 'viem'
import { type Network, networkByChain } from '../networks'
import { type Outcome, type Prepared, Refused, type Transfer, TransferError, type TransferRequest } from '../types'

/** Far above any plain transfer, also on rollups. A server that asks for more is broken or dishonest. */
const MAX_GAS = 5_000_000n
const oracleAbi = parseAbi(['function getL1Fee(bytes) view returns (uint256)'])
export type EvmTransfer = Transfer & { chainId: number; nonce: number; maxGasCost: bigint }

export function readTransfer(unsigned: Hex): EvmTransfer {
  const tx = parseTransaction(unsigned)
  if (tx.type !== 'eip1559' || !tx.to || !tx.chainId || !tx.gas || !tx.maxFeePerGas) throw new Error('Unsupported transaction')
  const common = { chainId: tx.chainId, nonce: tx.nonce ?? 0, maxGasCost: tx.gas * tx.maxFeePerGas }
  if (!tx.data || tx.data === '0x') return { ...common, to: getAddress(tx.to), asset: 'native', amount: tx.value ?? 0n }
  const call = decodeFunctionData({ abi: erc20Abi, data: tx.data })
  if (call.functionName !== 'transfer' || tx.value) throw new Error('Unsupported transaction')
  const [to, amount] = call.args
  if (encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [to, amount] }) !== tx.data) throw new Error('Unexpected data in the transaction')
  return { ...common, to: getAddress(to), asset: getAddress(tx.to), amount }
}

type Request = TransferRequest & { client: PublicClient; network: Network; from: Address; to: Address }

export async function prepareTransfer({ client, network, from, to, holding, native, amount }: Request): Promise<Prepared> {
  const isNative = holding.asset === 'native'
  if (!isNative && to.toLowerCase() === holding.asset.toLowerCase()) throw new TransferError('token-contract')
  let value = amount === 'all' ? holding.balance : amount
  if (value <= 0n) throw new TransferError('amount')
  if (value > holding.balance) throw new TransferError('balance')
  if (native.balance === 0n) throw new TransferError('gas')

  const target = isNative ? to : (holding.asset as Address)
  const data = isNative ? undefined : encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [to, value] })
  let nonce: number, fees: { maxFeePerGas: bigint; maxPriorityFeePerGas: bigint }, estimate: bigint
  try {
    [nonce, fees, estimate] = await Promise.all([
      client.getTransactionCount({ address: from, blockTag: 'pending' }),
      client.estimateFeesPerGas({ chain: client.chain, type: 'eip1559' }),
      client.estimateGas({ account: from, to: target, value: isNative ? 1n : 0n, data }),
    ])
  } catch (e) {
    if (e instanceof BaseError && e.walk((x) => x instanceof InsufficientFundsError)) throw new TransferError('gas', e)
    if (e instanceof BaseError && e.walk((x) => (x as Error).name === 'ExecutionRevertedError')) throw new TransferError('rejected', e)
    throw e
  }
  const gas = estimate > 21000n ? (estimate * 12n) / 10n : estimate
  if (gas > MAX_GAS) throw new TransferError('rejected')
  const build = (amount: bigint) => serializeTransaction({
    type: 'eip1559', chainId: network.chainId, nonce, to: target, value: isNative ? amount : 0n, data, gas, maxFeePerGas: fees.maxFeePerGas, maxPriorityFeePerGas: fees.maxPriorityFeePerGas,
  })
  // Rollups also charge for publishing the data to Ethereum. That part can rise before the block, so keep a margin.
  const l1Fee = network.l1FeeOracle ? ((await client.readContract({ address: network.l1FeeOracle, abi: oracleAbi, functionName: 'getL1Fee', args: [build(value)] })) * 13n) / 10n : 0n
  const maxFee = gas * fees.maxFeePerGas + l1Fee
  if (isNative && amount === 'all') value = holding.balance - maxFee
  if (value <= 0n || (isNative ? value + maxFee : maxFee) > native.balance) throw new TransferError('gas')

  const unsigned = build(value)
  const transfer = readTransfer(unsigned)
  if (transfer.to.toLowerCase() !== to.toLowerCase() || transfer.amount !== value || transfer.asset.toLowerCase() !== holding.asset.toLowerCase() || networkByChain(transfer.chainId)?.id !== network.id) throw new Error('The transaction does not match the request')
  return { unsigned, transfer, maxFee }
}

/** Confirms the worker signed the same bytes with the right key. Returns the transaction hash. */
export async function verifySigned(unsigned: Hex, signed: Hex, from: Address): Promise<Hex> {
  const { r, s, yParity, v, ...tx } = parseTransaction(signed)
  if (serializeTransaction(tx as Parameters<typeof serializeTransaction>[0]) !== unsigned) throw new Error('The signed transaction differs')
  if ((await recoverTransactionAddress({ serializedTransaction: signed as `0x02${string}` })) !== from) throw new Error('Signed by the wrong account')
  return keccak256(signed)
}

/** What nodes say when they looked at a transaction and will not take it. Anything else is a problem of the server. */
const REFUSAL = /insufficient|nonce|underpriced|intrinsic|exceeds|fee cap|fee too low|max ?fee|invalid sender|chain ?id|signature|decod|rlp|out of gas|gas (limit|required)/i
const BUSY = /rate.?limit|too many|limit exceeded|exceeds defined limit|quota|unavailable|timed? ?out/i
const text = (e: unknown) => String((e as { details?: string }).details ?? (e as Error).message)
const isKnown = async (client: PublicClient, hash: Hex) => (await client.request({ method: 'eth_getTransactionByHash', params: [hash] })) !== null

/** Hands the transaction to every server. It is refused only when all of them refuse, because one that failed may still have passed it on. */
export async function broadcast(each: PublicClient[], signed: Hex) {
  const verdicts = await Promise.all(each.map(async (client) => {
    try { await client.sendRawTransaction({ serializedTransaction: signed }); return null } catch (e) {
      const reason = text(e)
      if (/already known|already imported|known transaction/i.test(reason)) return null
      return REFUSAL.test(reason) && !BUSY.test(reason) ? new Refused(reason.slice(0, 160), { cause: e }) : (e as Error)
    }
  }))
  if (verdicts.some((v) => v === null)) return
  // A used number can also mean that this very transaction is already in a block.
  if (verdicts.some((v) => /nonce/i.test(v!.message)) && (await Promise.all(each.map((c) => isKnown(c, keccak256(signed)).catch(() => false)))).some(Boolean)) return
  throw verdicts.find((v) => !(v instanceof Refused)) ?? verdicts[0]!
}

/** After this time, a transfer that no server knows is given up. Sending it again uses the same number, so only one of the two can ever be carried out. */
const PATIENCE = 60 * 60_000
export async function readOutcome(client: PublicClient, each: PublicClient[], hash: Hex, time: number): Promise<Outcome> {
  const receipt = await client.getTransactionReceipt({ hash }).catch((e: Error) => { if (e.name === 'TransactionReceiptNotFoundError') return null; throw e })
  if (!receipt) {
    const lost = Date.now() > time + PATIENCE && (await Promise.all(each.map((c) => isKnown(c, hash)))).every((known) => !known)
    return lost ? { status: 'failed', fee: 0n } : { status: 'pending' }
  }
  const l1 = (receipt as { l1Fee?: bigint | string | null }).l1Fee
  return { status: receipt.status === 'success' ? 'success' : 'failed', fee: receipt.gasUsed * receipt.effectiveGasPrice + (l1 ? BigInt(l1) : 0n) }
}
