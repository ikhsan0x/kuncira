// Writes and reads the two kinds of TRON transaction this wallet makes: a transfer of TRX, and a transfer of a TRC-20 token.
import { bytesToHex, decodeFunctionData, encodeFunctionData, erc20Abi, type Hex, hexToBytes, recoverAddress, sha256, stringToBytes } from 'viem'
import { bytesOf, decodeFields, encodeFields, numberOf } from '../protobuf'
import type { Address, Transfer } from '../types'
import { fromBytes, fromEvm, toBytes, toEvm } from './address'

export type TronTransaction = {
  /** Bytes 6 and 7 of a recent block's number, and bytes 8 to 15 of its ID. They tie the transaction to one network. */
  blockNumber: Uint8Array; blockHash: Uint8Array
  /** Milliseconds. After `expiration` the network no longer accepts the transaction. */
  expiration: bigint; timestamp: bigint
  /** The most TRX, in sun, that a contract call can burn for energy. */
  feeLimit: bigint
  owner: Address; transfer: Transfer
}
const TRANSFER = { type: 1n, url: 'type.googleapis.com/protocol.TransferContract' }
const TRIGGER = { type: 31n, url: 'type.googleapis.com/protocol.TriggerSmartContract' }
const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i])

export const transferCall = (to: Address, amount: bigint): Hex => encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [toEvm(to), amount] })

export function encodeTransaction(tx: TronTransaction): Hex {
  const { to, asset, amount } = tx.transfer
  const [kind, value] = asset === 'native'
    ? [TRANSFER, encodeFields([[1, toBytes(tx.owner)], [2, toBytes(to)], [3, amount]])]
    : [TRIGGER, encodeFields([[1, toBytes(tx.owner)], [2, toBytes(asset)], [4, hexToBytes(transferCall(to, amount))]])]
  const contract = encodeFields([[1, kind.type], [2, encodeFields([[1, stringToBytes(kind.url)], [2, value]])]])
  return bytesToHex(encodeFields([[1, tx.blockNumber], [4, tx.blockHash], [8, tx.expiration], [11, contract], [14, tx.timestamp], [18, tx.feeLimit]]))
}

/** Reads the bytes back. It fails unless writing the result gives the same bytes again. */
export function decodeTransaction(unsigned: Hex): TronTransaction {
  const raw = decodeFields(hexToBytes(unsigned))
  const contract = decodeFields(bytesOf(raw, 11))
  const parameter = decodeFields(bytesOf(contract, 2))
  const call = decodeFields(bytesOf(parameter, 2))
  let transfer: Transfer
  if (numberOf(contract, 1) === TRANSFER.type) transfer = { to: fromBytes(bytesOf(call, 2)), asset: 'native', amount: numberOf(call, 3) }
  else {
    const { functionName, args } = decodeFunctionData({ abi: erc20Abi, data: bytesToHex(bytesOf(call, 4)) })
    if (functionName !== 'transfer') throw new Error('Unsupported transaction')
    transfer = { to: fromEvm(args[0]), asset: fromBytes(bytesOf(call, 2)), amount: args[1] }
  }
  const tx: TronTransaction = {
    blockNumber: bytesOf(raw, 1), blockHash: bytesOf(raw, 4), expiration: numberOf(raw, 8), timestamp: numberOf(raw, 14), feeLimit: numberOf(raw, 18),
    owner: fromBytes(bytesOf(call, 1)), transfer,
  }
  if (tx.blockNumber.length !== 2 || tx.blockHash.length !== 8 || encodeTransaction(tx) !== unsigned) throw new Error('Unsupported transaction')
  return tx
}

export const transactionId = (unsigned: Hex) => sha256(unsigned).slice(2)
export const attachSignature = (unsigned: Hex, signature: Hex): Hex => bytesToHex(encodeFields([[1, hexToBytes(unsigned)], [2, hexToBytes(signature)]]))

/** Confirms that the vault signed the same bytes with the right key. Returns the transaction's ID. */
export async function verifySigned(unsigned: Hex, signed: Hex, from: Address): Promise<string> {
  const parts = decodeFields(hexToBytes(signed))
  const signature = bytesOf(parts, 2)
  if (!same(bytesOf(parts, 1), hexToBytes(unsigned)) || signature.length !== 65 || attachSignature(unsigned, bytesToHex(signature)) !== signed) throw new Error('The signed transaction differs')
  if (fromEvm(await recoverAddress({ hash: sha256(unsigned), signature: bytesToHex(signature) })) !== from) throw new Error('Signed by the wrong account')
  return transactionId(unsigned)
}
