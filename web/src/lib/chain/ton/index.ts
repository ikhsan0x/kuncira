import type { AddressCheck, ChainKind } from '../types'
import { accountOf, checkTon, MAINNET, parseAddress, TESTNET, type TonNet } from './address'
import { openTon } from './chain'
import { decodeOrder, MEMO_BYTES, verifySigned } from './message'
import { TonServers } from './servers'

const cache = new Map<string, TonServers>()

/** A payment link can hold a memo. Losing it could mean losing the coins, so it is kept. */
function fromScan(net: TonNet, text: string): AddressCheck {
  const [start = '', query = ''] = text.trim().replace(/^ton:\/\/transfer\//i, '').split('?') as [string, string?]
  const check = checkTon(net, start)
  const memo = new URLSearchParams(query).get('text')?.trim()
  return check.address && memo ? { ...check, memo } : check
}
const make = (net: TonNet): ChainKind => ({
  name: net.name,
  start: net.test ? '0Q, kQ, UQ, EQ' : 'UQ, EQ',
  memo: MEMO_BYTES,
  check: (text) => checkTon(net, text),
  fromScan: (text) => fromScan(net, text),
  read: (unsigned, owner) => decodeOrder(net, accountOf(owner), unsigned).transfer,
  verify: async (unsigned, signed, owner) => verifySigned(net, accountOf(owner), unsigned, signed),
  same: (a, b) => { const [x, y] = [parseAddress(a), parseAddress(b)]; return !!x && x.account === y?.account },
  owns: (owner, address) => parseAddress(address)?.account === accountOf(owner),
  async open(network, url) {
    const urls = url ? [url] : network.rpc
    const id = `${network.id} ${urls.join(' ')}`
    const servers = cache.get(id) ?? new TonServers(network, urls)
    cache.set(id, servers)
    await servers.ready()
    return openTon(net, network, servers)
  },
})
export const ton = make(MAINNET)
export const tonTestnet = make(TESTNET)
