// Turns the wallet's seed into addresses and signatures, one entry for each family of networks. Runs only inside the vault worker.
import { ed25519 } from '@noble/curves/ed25519.js'
import { type Hex, hexToBytes, parseTransaction, serializeTransaction, sha256, toHex, type TransactionSerializableEIP1559 } from 'viem'
import { HDKey, hdKeyToAccount, privateKeyToAddress, sign } from 'viem/accounts'
import { addressOfKey, BITCOIN, type Coin, DOGECOIN, DOGECOIN_TESTNET, LITECOIN, TESTNET } from '../chain/bitcoin/coin'
import { readPlan, signPlan } from '../chain/bitcoin/plan'
import type { Family } from '../chain/networks'
import { readCall, readTransfer } from '../chain/evm/read'
import { forSigning, readTypedData } from '../chain/evm/typed-data'
import { fromBytes } from '../chain/solana/address'
import { attachSignature as attachToMessage, decodeMessage } from '../chain/solana/message'
import { formatAddress, MAINNET, TESTNET as TON_TESTNET, type TonNet } from '../chain/ton/address'
import { accountOfKey, signOrder } from '../chain/ton/message'
import { addressOfKey as suiAddress, chainOf } from '../chain/sui/address'
import { signOrder as signSui } from '../chain/sui/transaction'
import { fromEvm } from '../chain/tron/address'
import { attachSignature, decodeTransaction } from '../chain/tron/transaction'
import { accountOfKey as xrpAccount, signPayment } from '../chain/xrp/transaction'
import { ed25519Secret } from './slip10'

export type Signer = {
  /** What the first `count` accounts are on this network. */
  addresses(seed: Uint8Array, count: number): string[]
  /** Signs exactly the bytes that the confirmation screen decoded, and nothing this wallet does not know. */
  sign(seed: Uint8Array, account: number, unsigned: string): Promise<string>
}
const each = <T>(count: number, make: (account: number) => T) => Array.from({ length: count }, (_, i) => make(i))

/** The secp256k1 key at a BIP-32 path. */
function keyAt(root: HDKey, path: string): Hex {
  const { privateKey } = root.derive(path)
  if (!privateKey) throw new Error('No private key')
  return toHex(privateKey)
}
const tronKey = (root: HDKey, account: number) => keyAt(root, `m/44'/195'/0'/0/${account}`)
const solanaKey = (seed: Uint8Array, account: number) => ed25519Secret(seed, [44, 501, account, 0])

/** BIP-84. An account is given as its extended public key, because its addresses change. */
const likeBitcoin = (coin: Coin): Signer => {
  const account = (seed: Uint8Array, index: number) => HDKey.fromMasterSeed(seed).derive(`m/84'/${coin.type}'/${index}'`)
  return {
    addresses: (seed, count) => each(count, (i) => account(seed, i).publicExtendedKey),
    async sign(seed, index, unsigned) {
      const node = account(seed, index)
      return signPlan(coin, readPlan(coin, node.publicExtendedKey, unsigned), ([branch, i]) => node.deriveChild(branch).deriveChild(i).privateKey!.slice())
    },
  }
}

/** One address for each account, like Trust Wallet does it for the first one. */
const likeDogecoin = (coin: Coin): Signer => {
  const node = (seed: Uint8Array, account: number) => HDKey.fromMasterSeed(seed).derive(`m/44'/${coin.type}'/${account}'/0/0`)
  return {
    addresses: (seed, count) => each(count, (i) => addressOfKey(coin, node(seed, i).publicKey!)),
    async sign(seed, account, unsigned) {
      const key = node(seed, account)
      return signPlan(coin, readPlan(coin, addressOfKey(coin, key.publicKey!), unsigned), () => key.privateKey!.slice())
    },
  }
}

/** One address for each account, on the path that Ledger devices use, and Trust Wallet for the first one. */
const likeXrp = (type: number): Signer => {
  const node = (seed: Uint8Array, account: number) => HDKey.fromMasterSeed(seed).derive(`m/44'/${type}'/${account}'/0/0`)
  return {
    addresses: (seed, count) => each(count, (i) => xrpAccount(node(seed, i).publicKey!)),
    async sign(seed, account, unsigned) { const key = node(seed, account).privateKey!; try { return signPayment(unsigned, key) } finally { key.fill(0) } },
  }
}

/** The path that Sui's own wallet uses, and Trust Wallet for the first account. */
const likeSui = (family: 'sui' | 'sui-testnet'): Signer => {
  const withKey = <T>(seed: Uint8Array, account: number, use: (secret: Uint8Array) => T): T => { const key = ed25519Secret(seed, [44, 784, account, 0, 0]); try { return use(key) } finally { key.fill(0) } }
  return {
    addresses: (seed, count) => each(count, (i) => withKey(seed, i, (key) => suiAddress(ed25519.getPublicKey(key)))),
    sign: async (seed, account, unsigned) => withKey(seed, account, (key) => signSui(unsigned, chainOf(family), key)),
  }
}

/** The path and the contract that Trust Wallet uses. */
const likeTon = (net: TonNet): Signer => {
  const withKey = <T>(seed: Uint8Array, account: number, use: (secret: Uint8Array) => T): T => { const key = ed25519Secret(seed, [44, 607, account]); try { return use(key) } finally { key.fill(0) } }
  const accountAt = (seed: Uint8Array, i: number) => withKey(seed, i, (key) => accountOfKey(net, ed25519.getPublicKey(key)))
  return {
    addresses: (seed, count) => each(count, (i) => formatAddress(net, accountAt(seed, i))),
    sign: async (seed, account, unsigned) => withKey(seed, account, (key) => signOrder(net, accountAt(seed, account), unsigned, key)),
  }
}

const evmAccount = (seed: Uint8Array, account: number) => hdKeyToAccount(HDKey.fromMasterSeed(seed), { addressIndex: account })
/** Only for bytes that were read before. */
async function signEvm(seed: Uint8Array, account: number, unsigned: Hex): Promise<Hex> {
  const tx = parseTransaction(unsigned) as TransactionSerializableEIP1559
  if (serializeTransaction(tx) !== unsigned) throw new Error('The transaction changed while decoding')
  return evmAccount(seed, account).signTransaction(tx)
}

export const SIGNERS: Record<Family, Signer> = {
  evm: {
    addresses(seed, count) { const root = HDKey.fromMasterSeed(seed); return each(count, (i) => hdKeyToAccount(root, { addressIndex: i }).address) },
    async sign(seed, account, unsigned) { readTransfer(unsigned as Hex); return signEvm(seed, account, unsigned as Hex) },
  },
  tron: {
    addresses(seed, count) { const root = HDKey.fromMasterSeed(seed); return each(count, (i) => fromEvm(privateKeyToAddress(tronKey(root, i)))) },
    async sign(seed, account, unsigned) {
      const key = tronKey(HDKey.fromMasterSeed(seed), account)
      if (decodeTransaction(unsigned as Hex).owner !== fromEvm(privateKeyToAddress(key))) throw new Error('Another account')
      return attachSignature(unsigned as Hex, await sign({ hash: sha256(unsigned as Hex), privateKey: key, to: 'hex' }))
    },
  },
  solana: {
    addresses: (seed, count) => each(count, (i) => { const key = solanaKey(seed, i); try { return fromBytes(ed25519.getPublicKey(key)) } finally { key.fill(0) } }),
    async sign(seed, account, unsigned) {
      const key = solanaKey(seed, account)
      try {
        if (decodeMessage(unsigned as Hex).owner !== fromBytes(ed25519.getPublicKey(key))) throw new Error('Another account')
        return attachToMessage(unsigned as Hex, ed25519.sign(hexToBytes(unsigned as Hex), key))
      } finally { key.fill(0) }
    },
  },
  bitcoin: likeBitcoin(BITCOIN),
  'bitcoin-testnet': likeBitcoin(TESTNET),
  litecoin: likeBitcoin(LITECOIN),
  dogecoin: likeDogecoin(DOGECOIN),
  'dogecoin-testnet': likeDogecoin(DOGECOIN_TESTNET),
  xrp: likeXrp(144),
  // Payments do not name their network. With another key, one of test coins can never be repeated with real ones.
  'xrp-testnet': likeXrp(1),
  sui: likeSui('sui'),
  'sui-testnet': likeSui('sui-testnet'),
  ton: likeTon(MAINNET),
  'ton-testnet': likeTon(TON_TESTNET),
}
export const FAMILIES = Object.keys(SIGNERS) as Family[]

/**
 * Signs a message with the EVM account, for logging in to an app. It takes the text itself and adds the prefix of EIP-191,
 * which no transaction can begin with. A finished hash is never signed, because nobody could know what it stands for.
 */
export async function signMessage(seed: Uint8Array, account: number, message: Hex): Promise<Hex> {
  if (!/^0x([0-9a-f]{2})*$/.test(message)) throw new Error('Not a message')
  return evmAccount(seed, account).signMessage({ message: { raw: message } })
}
/** Signs a call of a contract for an app. It has a door of its own, so that no screen for a transfer can ever end in one, or the other way round. */
export async function signCall(seed: Uint8Array, account: number, unsigned: Hex): Promise<Hex> { readCall(unsigned); return signEvm(seed, account, unsigned) }
/** Signs structured data (EIP-712) in the one form that the confirmation screen shows. The hash is worked out here, and its prefix keeps it apart from transactions and texts. */
export async function signTypedData(seed: Uint8Array, account: number, text: string): Promise<Hex> {
  const read = readTypedData(text)
  if (read.text !== text) throw new Error('The data changed while reading')
  return evmAccount(seed, account).signTypedData(forSigning(read))
}
/** The addresses of one account, one for each family. Where they change, it is the public key they come from. */
export type AccountAddresses = Record<Family, string>
