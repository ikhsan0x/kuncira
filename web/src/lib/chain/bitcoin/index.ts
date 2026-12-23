import type { ChainKind } from '../types'
import { bitcoinServers, openBitcoin } from './chain'
import { addressAt, BITCOIN, checkCoin, type Coin, LITECOIN, ownsAddress, TESTNET } from './coin'
import { readPlan, verifySigned } from './plan'

const make = (coin: Coin): ChainKind => ({
  name: coin.name,
  start: coin.start,
  check: (text) => checkCoin(coin, text),
  fromScan: (text) => checkCoin(coin, text.trim().replace(new RegExp(`^${coin.scheme}:`, 'i'), '').split(/[?&]/)[0] ?? ''),
  read: (unsigned, owner) => { const { to, amount } = readPlan(coin, owner, unsigned); return { to, asset: 'native', amount } },
  verify: async (unsigned, signed, owner) => verifySigned(coin, owner, unsigned, signed),
  receive: (owner, index) => addressAt(coin, owner, 0, index),
  owns: (owner, address, count) => checkCoin(coin, address).address === address && ownsAddress(coin, owner, address, count),
  speeds: { slow: coin.speeds.slow[0] * coin.minutes, normal: coin.speeds.normal[0] * coin.minutes, fast: coin.speeds.fast[0] * coin.minutes },
  open: async (network, url) => {
    const servers = bitcoinServers(network, url ? [url] : network.rpc)
    await servers.ready()
    return openBitcoin(coin, network, servers)
  },
})
export const bitcoin = make(BITCOIN)
export const bitcoinTestnet = make(TESTNET)
export const litecoin = make(LITECOIN)
