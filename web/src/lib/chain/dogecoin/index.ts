import { checkCoin, type Coin, DOGECOIN, DOGECOIN_TESTNET } from '../bitcoin/coin'
import { readPlan, verifySigned } from '../bitcoin/plan'
import type { ChainKind } from '../types'
import { dogecoinServers, openDogecoin } from './chain'

const make = (coin: Coin): ChainKind => ({
  name: coin.name,
  start: coin.start,
  check: (text) => checkCoin(coin, text),
  fromScan: (text) => checkCoin(coin, text.trim().replace(/^(dogecoin|doge):/i, '').split(/[?&]/)[0] ?? ''),
  read: (unsigned, owner) => { const { to, amount } = readPlan(coin, owner, unsigned); return { to, asset: 'native', amount } },
  verify: async (unsigned, signed, owner) => verifySigned(coin, owner, unsigned, signed),
  speeds: { slow: coin.speeds.slow[0] * coin.minutes, normal: coin.speeds.normal[0] * coin.minutes, fast: coin.speeds.fast[0] * coin.minutes },
  open: async (network, url) => {
    const servers = dogecoinServers(network, url)
    // Without a node, the balance can still be shown. A server of the user's own must be able to do everything.
    if (url) await servers.nodes.ready()
    return openDogecoin(coin, network, servers)
  },
})
export const dogecoin = make(DOGECOIN)
export const dogecoinTestnet = make(DOGECOIN_TESTNET)
