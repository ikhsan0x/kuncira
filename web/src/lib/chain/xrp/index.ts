import type { ChainKind } from '../types'
import { checkXrp, MAINNET, TESTNET, type XrpNet } from './address'
import { openXrp, transferOf, xrpServers } from './chain'
import { decodePayment, verifySigned } from './transaction'

const make = (net: XrpNet, name: string): ChainKind => ({
  name,
  start: net.start,
  memo: 10,
  tag: true,
  check: (text) => checkXrp(net, text),
  fromScan(text) {
    const [address = '', query = ''] = text.trim().replace(/^(xrpl|ripple|xrp):(\/\/)?/i, '').split('?')
    const found = checkXrp(net, address)
    const values = new URLSearchParams(query)
    const tag = values.get('dt') ?? values.get('tag')
    return found.address && found.memo === undefined && tag && /^\d{1,10}$/.test(tag) ? { address: found.address, memo: tag } : found
  },
  read: (unsigned, owner) => { const p = decodePayment(unsigned); if (p.account !== owner) throw new Error('Another account'); return transferOf(p) },
  verify: async (unsigned, signed, owner) => { if (decodePayment(unsigned).account !== owner) throw new Error('Another account'); return verifySigned(unsigned, signed) },
  open: async (network, url) => {
    const servers = xrpServers(network, url ? [url] : network.rpc)
    await servers.ready()
    return openXrp(network, servers)
  },
})
export const xrp = make(MAINNET, 'XRP Ledger')
export const xrpTestnet = make(TESTNET, 'XRP Ledger Testnet')
