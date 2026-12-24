// What a connected app asks for, read from its request. Only what is understood here can be approved. What an app says about fees,
// counters or gas is left out on purpose, because the wallet works that out itself.
import { RpcError, RpcErrorCode, type WalletRequest } from '@jabat/core'
import { type Address as EvmAddress, type Hex, hexToBytes, serializeTransaction, stringToHex } from 'viem'
import { checkAddress } from '../chain/evm/address'
import { readTransfer } from '../chain/evm/read'
import { type AssetId, type Network, networkByChain } from '../chain/networks'

export type Ask =
  /** `text` is null when the bytes are no text. `login` is the website that the message logs in to. */
  | { kind: 'message'; message: Hex; text: string | null; login?: string }
  | { kind: 'transfer'; network: Network; to: EvmAddress; asset: AssetId; amount: bigint }
  /** Wallets can do this, but Kuncira does not. Somebody pressed a button for it, so they are told why nothing happens. */
  | { kind: 'unsupported'; method: string }

export const UNSUPPORTED = 4200
const invalid = (why: string) => new RpcError(RpcErrorCode.InvalidParams, why)
const same = (a: unknown, b: string) => typeof a === 'string' && a.toLowerCase() === b.toLowerCase()

/** Reads a request to `owner`, or throws the answer that the app gets. */
export function readRequest({ chainId, method, params }: Pick<WalletRequest, 'chainId' | 'method' | 'params'>, owner: EvmAddress): Ask {
  const network = networkOf(chainId)
  if (!network) throw new RpcError(RpcErrorCode.Unauthorized, 'This network was not shared')
  const list = Array.isArray(params) ? (params as unknown[]) : []
  switch (method) {
    case 'personal_sign': return readMessage(list, owner)
    case 'eth_sendTransaction': return readTransaction(list[0], owner, network)
    case 'eth_signTypedData_v4':
    case 'wallet_sendCalls': return { kind: 'unsupported', method }
    default: throw new RpcError(UNSUPPORTED, `Kuncira does not support ${method}`)
  }
}

/** The network with this CAIP-2 name, if Kuncira has it. */
export function networkOf(chainId: string): Network | undefined {
  const number = /^eip155:([1-9]\d*)$/.exec(chainId)?.[1]
  const network = number ? networkByChain(Number(number)) : undefined
  return network?.family === 'evm' ? network : undefined
}

function readMessage([first, second]: unknown[], owner: EvmAddress): Ask {
  // Some apps give the two in the other order.
  const [given, address] = same(first, owner) && !same(second, owner) ? [second, first] : [first, second]
  if (typeof given !== 'string') throw invalid('The message is missing')
  if (!same(address, owner)) throw new RpcError(RpcErrorCode.Unauthorized, 'This account was not shared')
  const message = (/^0x([0-9a-f]{2})*$/i.test(given) ? given.toLowerCase() : stringToHex(given)) as Hex
  const text = decode(message)
  const login = text === null ? undefined : loginOf(text)
  return { kind: 'message', message, text, ...(login !== undefined && { login }) }
}

function decode(message: Hex): string | null {
  try { return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(hexToBytes(message)) } catch { return null }
}

/** The website in a login message (ERC-4361), also when the rest of the message is not as it should be. */
export function loginOf(text: string): string | undefined {
  const domain = /^(?:[a-z][a-z\d+.-]*:\/\/)?(\S+) wants you to sign in with your Ethereum account:/i.exec(text)?.[1]
  return domain?.split('@').at(-1)!.toLowerCase()
}

/** The website of an app, as it says itself. */
export const hostOf = (url: string) => (URL.canParse(url) ? new URL(url).host : null)

function readTransaction(given: unknown, owner: EvmAddress, network: Network): Ask {
  if (typeof given !== 'object' || given === null) throw invalid('The transaction is missing')
  const { from, to, value = '0x0', data, input, chainId } = given as Record<string, unknown>
  if (!same(from, owner)) throw new RpcError(RpcErrorCode.Unauthorized, 'This account was not shared')
  if (chainId !== undefined && Number(chainId) !== network.chainId) throw invalid('The transaction is for another network')
  if (typeof value !== 'string' || !/^0x[\da-f]{1,64}$/i.test(value)) throw invalid('The value is not a number')
  const call = data ?? input ?? '0x'
  if (typeof call !== 'string' || !/^0x([\da-f]{2})*$/i.test(call)) throw invalid('The data is not in hex')
  if (data !== undefined && input !== undefined && data !== input) throw invalid('The transaction has two kinds of data')
  const unsupported: Ask = { kind: 'unsupported', method: 'eth_sendTransaction' }
  // Without a recipient it makes a contract, and with authorizations it hands over the account.
  if (to === undefined || to === null || 'authorizationList' in given) return unsupported
  const target = checkAddress(String(to)).address as EvmAddress | undefined
  if (!target) throw invalid('The recipient is not an address')
  try {
    // Read by the same code that reads what is signed. The rest is only there to make it complete.
    const transfer = readTransfer(serializeTransaction({ type: 'eip1559', chainId: network.chainId, to: target, value: BigInt(value), data: call.toLowerCase() as Hex, gas: 1n, maxFeePerGas: 1n }))
    const recipient = checkAddress(transfer.to).address as EvmAddress | undefined
    return recipient ? { kind: 'transfer', network, to: recipient, asset: transfer.asset, amount: transfer.amount } : unsupported
  } catch { return unsupported }
}

/** Characters that take no room or turn the text around them, so that it could say something else than it seems to. Those that join emoji are fine. */
const HIDDEN = /(?<!\p{Extended_Pictographic}\uFE0F?)\u200D|(?![\n\t\u200D])[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\p{Co}\p{Cn}]/gu
/** Shows hidden characters by their number. */
export const showHidden = (text: string) => text.replace(HIDDEN, (c) => `⟨U+${c.codePointAt(0)!.toString(16).toUpperCase().padStart(4, '0')}⟩`)
/** What an app calls itself, on one line. */
export const nameOf = (name: string) => showHidden(name.replace(/\s+/g, ' ').trim()).slice(0, 60)
