// What an unsigned transaction does, read from its bytes. The confirmation screen shows this, and the vault signs nothing else.
import { decodeFunctionData, encodeFunctionData, erc20Abi, getAddress, type Hex, parseTransaction } from 'viem'
import type { Transfer } from '../types'

export type EvmTransfer = Transfer & { chainId: number; nonce: number; maxGasCost: bigint }

export function readTransfer(unsigned: Hex): EvmTransfer {
  const tx = parseTransaction(unsigned)
  if (tx.type !== 'eip1559' || !tx.to || !tx.chainId || !tx.gas || !tx.maxFeePerGas || tx.accessList?.length) throw new Error('Unsupported transaction')
  const common = { chainId: tx.chainId, nonce: tx.nonce ?? 0, maxGasCost: tx.gas * tx.maxFeePerGas }
  if (!tx.data || tx.data === '0x') return { ...common, to: getAddress(tx.to), asset: 'native', amount: tx.value ?? 0n }
  const call = decodeFunctionData({ abi: erc20Abi, data: tx.data })
  if (call.functionName !== 'transfer' || tx.value) throw new Error('Unsupported transaction')
  const [to, amount] = call.args
  if (encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [to, amount] }) !== tx.data) throw new Error('Unexpected data in the transaction')
  return { ...common, to: getAddress(to), asset: getAddress(tx.to), amount }
}
