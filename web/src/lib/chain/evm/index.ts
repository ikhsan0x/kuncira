import type { Address as EvmAddress, Hex } from 'viem'
import type { ChainKind } from '../types'
import { addressFromScan, checkAddress } from './address'
import { lookupToken, readHoldings, readPrices } from './balances'
import { connect } from './client'
import { readTransfer } from './read'
import { broadcast, prepareTransfer, readOutcome, verifySigned } from './transfer'

/** Ethereum and every network that works like it. */
export const evm: ChainKind = {
  name: 'EVM',
  start: '0x',
  check: checkAddress,
  fromScan: addressFromScan,
  read: (unsigned) => readTransfer(unsigned as Hex),
  verify: (unsigned, signed, from) => verifySigned(unsigned as Hex, signed as Hex, from as EvmAddress),
  async open(network, url) {
    const { client, each } = await connect(network, url)
    return {
      holdings: (owner, custom) => readHoldings(client, network, owner as EvmAddress, custom),
      lookup: (contract) => lookupToken(client, network, contract as EvmAddress),
      prepare: (request) => prepareTransfer({ client, network, ...request, from: request.from as EvmAddress, to: request.to as EvmAddress }),
      broadcast: (signed) => broadcast(each, signed as Hex),
      outcome: ({ hash, time }) => readOutcome(client, each, hash as Hex, time),
      prices: (feeds) => readPrices(client, feeds),
    }
  },
}
