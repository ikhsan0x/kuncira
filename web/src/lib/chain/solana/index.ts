import type { Hex } from 'viem'
import type { ChainKind } from '../types'
import { checkSolana } from './address'
import { caller, openSolana, solanaServers } from './chain'
import { decodeMessage, verifySigned } from './message'

export const solana: ChainKind = {
  name: 'Solana',
  start: '',
  check: checkSolana,
  fromScan: (text) => checkSolana(text.trim().replace(/^solana:/i, '').split(/[?&]/)[0] ?? ''),
  read: (unsigned) => decodeMessage(unsigned as Hex).transfer,
  verify: (unsigned, signed, from) => verifySigned(unsigned as Hex, signed, from),
  async open(network, url) {
    const servers = solanaServers(network, url ? [url] : network.rpc)
    await servers.ready()
    // Each server keeps different parts of the history, so all of them are asked. A custom server is used alone, for privacy.
    return openSolana(network, caller(servers), url ? [caller(servers)] : (network.history ?? network.rpc).map((u) => caller(solanaServers(network, [u]))))
  },
}
