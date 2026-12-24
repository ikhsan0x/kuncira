// What an unsigned transaction does, read from its bytes. The confirmation screen shows this, and the vault signs nothing else.
import { decodeFunctionData, encodeFunctionData, erc20Abi, getAddress, type Address, type Hex, parseTransaction } from 'viem'
import type { Call, Transfer } from '../types'

type Price = { chainId: number; nonce: number; maxGasCost: bigint }
export type EvmTransfer = Transfer & Price
export type EvmCall = Call & Price

/** Only the kind of transaction that this app builds itself. Others can hand over the account, or name things that the screen would not show. */
function open(unsigned: Hex) {
  const tx = parseTransaction(unsigned)
  if (tx.type !== 'eip1559' || !tx.to || !tx.chainId || !tx.gas || !tx.maxFeePerGas || tx.accessList?.length) throw new Error('Unsupported transaction')
  return { to: getAddress(tx.to), value: tx.value ?? 0n, data: tx.data ?? '0x', price: { chainId: tx.chainId, nonce: tx.nonce ?? 0, maxGasCost: tx.gas * tx.maxFeePerGas } }
}

export function readTransfer(unsigned: Hex): EvmTransfer {
  const { to: target, value, data, price } = open(unsigned)
  if (data === '0x') return { ...price, to: target, asset: 'native', amount: value }
  const call = decodeFunctionData({ abi: erc20Abi, data })
  if (call.functionName !== 'transfer' || value) throw new Error('Unsupported transaction')
  const [to, amount] = call.args
  if (encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [to, amount] }) !== data) throw new Error('Unexpected data in the transaction')
  return { ...price, to: getAddress(to), asset: target, amount }
}

const TRANSFER = '0xa9059cbb'
const APPROVE = '0x095ea7b3'
/** Data that calls a contract. A transfer has its own screen, so it must never come along here as something else. */
export const isCall = (data: Hex) => data.length >= 10 && !data.startsWith(TRANSFER)
export function readCall(unsigned: Hex): EvmCall {
  const { price, ...call } = open(unsigned)
  if (!isCall(call.data)) throw new Error('Not a call of a contract')
  if (call.data.startsWith(APPROVE) && (!readApproval(call.data) || call.value)) throw new Error('Unexpected data in the transaction')
  return { ...price, ...call }
}

/** The permission to take a token, if the data is exactly that. NFTs use the same function, with a number instead of an amount. */
export function readApproval(data: Hex): { spender: Address; amount: bigint } | null {
  if (!data.startsWith(APPROVE)) return null
  try {
    const { args } = decodeFunctionData({ abi: erc20Abi, data }) as { args: readonly [Address, bigint] }
    return approve(...args) === data ? { spender: getAddress(args[0]), amount: args[1] } : null
  } catch { return null }
}
export const approve = (spender: Address, amount: bigint) => encodeFunctionData({ abi: erc20Abi, functionName: 'approve', args: [spender, amount] })
