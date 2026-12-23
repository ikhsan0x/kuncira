import { base64 } from '@scure/base'
import type { ChainKind } from '../types'
import { chainOf, checkCoinType, checkSui, SUI } from './address'
import { openSui, suiServers } from './chain'
import { decodeOrder, verifySigned } from './transaction'

const make = (family: 'sui' | 'sui-testnet', name: string): ChainKind => ({
  name,
  start: '0x',
  check: checkSui,
  contract: checkCoinType,
  fromScan: (text) => checkSui(text.trim().replace(/^sui:/i, '').split(/[?&]/)[0] ?? ''),
  read(unsigned, owner) {
    const o = decodeOrder(base64.decode(unsigned), chainOf(family))
    if (o.sender !== owner) throw new Error('Another account')
    return { to: o.to, asset: o.coin === SUI ? 'native' : o.coin, amount: o.amount }
  },
  async verify(unsigned, signed, owner) {
    if (decodeOrder(base64.decode(unsigned), chainOf(family)).sender !== owner) throw new Error('Another account')
    return verifySigned(unsigned, chainOf(family), signed)
  },
  async open(network, url) {
    const servers = suiServers(network, url ? [url] : network.rpc)
    await servers.ready()
    return openSui(network, servers)
  },
})
export const sui = make('sui', 'Sui')
export const suiTestnet = make('sui-testnet', 'Sui Testnet')
