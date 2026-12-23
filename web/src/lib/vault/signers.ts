// Turns the wallet's seed into addresses and signatures, one entry for each family of networks. Runs only inside the vault worker.
import { type Hex, parseTransaction, serializeTransaction } from 'viem'
import { type HDKey, hdKeyToAccount } from 'viem/accounts'
import type { Family } from '../chain/networks'

export type Signer = {
  address(root: HDKey, account: number): string
  /** Signs exactly the bytes that the confirmation screen decoded, and nothing this wallet does not know. */
  sign(root: HDKey, account: number, unsigned: string): Promise<string>
}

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
}
export const FAMILIES = Object.keys(SIGNERS) as Family[]
/** The addresses of one account, one for each family. */
export type AccountAddresses = Record<Family, string>
