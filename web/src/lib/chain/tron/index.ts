import type { Hex } from 'viem'
import type { ChainKind } from '../types'
import { checkTron } from './address'
import { openTron, tronServers } from './chain'
import { decodeTransaction, verifySigned } from './transaction'

export const tron: ChainKind = {
  name: 'TRON',
  start: 'T',
  check: checkTron,
  fromScan: (text) => checkTron(text.trim().replace(/^tron:/i, '').split(/[?&]/)[0] ?? ''),
  read: (unsigned) => decodeTransaction(unsigned as Hex).transfer,
  verify: (unsigned, signed, from) => verifySigned(unsigned as Hex, signed as Hex, from),
  async open(network, url) {
    const servers = tronServers(network, url)
    await servers.ready()
    // A custom server is used alone, for privacy.
    return openTron(network, servers, url ? servers : network.history ? tronServers({ ...network, id: `${network.id} history`, rpc: network.history }) : undefined)
  },
}
