// Turns the wallet's seed into addresses and signatures, one entry for each family of networks. Runs only inside the vault worker.
import { type Hex, parseTransaction, serializeTransaction, sha256, toHex } from 'viem'
import { type HDKey, hdKeyToAccount, privateKeyToAddress, sign } from 'viem/accounts'
import type { Family } from '../chain/networks'
import { fromEvm } from '../chain/tron/address'
import { attachSignature, decodeTransaction } from '../chain/tron/transaction'

export type Signer = {
  address(root: HDKey, account: number): string
  /** Signs exactly the bytes that the confirmation screen decoded, and nothing this wallet does not know. */
  sign(root: HDKey, account: number, unsigned: string): Promise<string>
}

/** The secp256k1 key at a BIP-32 path. */
function keyAt(root: HDKey, path: string): Hex {
  const { privateKey } = root.derive(path)
  if (!privateKey) throw new Error('No private key')
  return toHex(privateKey)
}
const tronKey = (root: HDKey, account: number) => keyAt(root, `m/44'/195'/0'/0/${account}`)

export const SIGNERS: Record<Family, Signer> = {
  evm: {
    address: (root, account) => hdKeyToAccount(root, { addressIndex: account }).address,
    async sign(root, account, unsigned) {
      const tx = parseTransaction(unsigned as Hex)
      if (tx.type !== 'eip1559' || !tx.to || !tx.chainId) throw new Error('Unsupported transaction')
      if (serializeTransaction(tx) !== unsigned) throw new Error('The transaction changed while decoding')
      return hdKeyToAccount(root, { addressIndex: account }).signTransaction(tx)
    },
  },
  tron: {
    address: (root, account) => fromEvm(privateKeyToAddress(tronKey(root, account))),
    async sign(root, account, unsigned) {
      const key = tronKey(root, account)
      if (decodeTransaction(unsigned as Hex).owner !== fromEvm(privateKeyToAddress(key))) throw new Error('Another account')
      return attachSignature(unsigned as Hex, await sign({ hash: sha256(unsigned as Hex), privateKey: key, to: 'hex' }))
    },
  },
}
export const FAMILIES = Object.keys(SIGNERS) as Family[]
/** The addresses of one account, one for each family. */
export type AccountAddresses = Record<Family, string>
