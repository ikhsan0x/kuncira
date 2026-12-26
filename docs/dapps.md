# The apps in the browser

The start page of the browser in the Android app lists apps from [shared/dapps.json](../shared/dapps.json). A wrong address
there would lead people straight to a thief, so the list has rules:

- **The address comes from the project itself**: its site, its documentation or its repository. That page is the `source` of the
  entry. Search results, lists of others and advertisements do not count. A new address that only vouches for itself does not
  either: the former one has to lead to it, or the page of the company behind the project.
- **The app runs on a network of Kuncira** where apps can connect, which are the EVM networks.
- **The order within a group follows the use on the day of the check**, by the value kept in the contracts, or by volume for
  exchanges, as [DefiLlama](https://defillama.com) counts it. Nobody can pay for a place.
- **A listed app is not vetted.** The start page says so. Every signature is still read and tried out like that of any other site.
- **What signs data that Kuncira refuses is left out**, for example Hyperliquid, whose signatures are for another network than
  the open one. So are betting markets.
- **What its project closes is left out**, however well known it is, for example Balancer, which ended its app in 2026.

Check every address again before a release, and change `checked`.

## Logos

Each logo is unchanged, and was compared with the one on the project's own site or in its repository. Sets of icons are mostly
named after coins, whose picture can differ from the app's, and keep old ones for long. A file is from the project itself, or from
such a set under a free license. The notices are in [android/licenses/logos.txt](../android/licenses/logos.txt).

| App          | File from                                                             | Allowed by                                                            |
| ------------ | --------------------------------------------------------------------- | --------------------------------------------------------------------- |
| 1inch        | github.com/1inch/1inch-ai, `assets/logo.svg`                          | MIT License                                                           |
| Aave         | github.com/aave/interface, `public/favicon-192.png`                   | aave.com/brand: use on websites and promotional materials, unmodified |
| Aero         | aero.xyz, `brand-kit/aero-token.png`                                  | aero.xyz/brand: offered for download as brand assets                  |
| Across       | react-web3-icons, `bridge/across.svg`                                 | MIT License of the set                                                |
| Compound     | github.com/compound-finance/palisade, the mark in `compound-logo.svg` | GPL-3.0                                                               |
| CoW Swap     | github.com/cowprotocol/cowswap, `android-chrome-192x192.png`          | GPL-3.0                                                               |
| Curve        | github.com/curvefi/curve-assets, `branding/logo.png`                  | Its README: for any website that wishes to use it                     |
| ENS          | github.com/ensdomains/ens-app-v3, `android-chrome-192x192.png`        | MIT License                                                           |
| Ethena       | react-web3-icons, `defi/ethena.svg`                                   | MIT License of the set                                                |
| ether.fi     | react-web3-icons, `defi/ether-fi.svg`                                 | MIT License of the set                                                |
| GMX          | web3icons, `tokens/branded/GMX.svg`                                   | MIT License of the set                                                |
| Jumper       | github.com/jumperexchange/jumper-exchange, `logo-192x192.png`         | GPL-3.0                                                               |
| KyberSwap    | web3icons, `tokens/branded/KNC.svg`                                   | MIT License of the set                                                |
| Lido         | github.com/lidofinance/ethereum-staking-widget, `favicon-192x192.png` | GPL-3.0                                                               |
| Morpho       | github.com/morpho-org/morpho-lite-apps, `apps/lite/public/favicon.svg` | Its brand guidelines: to show that something works with Morpho       |
| OpenSea      | docs.opensea.io, `apple-touch-icon.png`                               | docs.opensea.io/docs/logos: use as provided, unmodified               |
| PancakeSwap  | web3icons, `exchanges/branded/pancake-swap.svg`                       | MIT License of the set                                                |
| Pendle       | react-web3-icons, `defi/pendle.svg`                                   | MIT License of the set                                                |
| Relay        | github.com/relayprotocol/relay-kit, `relay-mark.svg`                  | MIT License                                                           |
| Revoke.cash  | github.com/RevokeCash/brand-assets, `revoke-mark-filled-brand.svg`    | Its guidelines: for tiles of partners                                 |
| Sky          | react-web3-icons, `defi/sky.svg`                                      | MIT License of the set                                                |
| Spark        | react-web3-icons, `defi/spark.svg`                                    | MIT License of the set                                                |
| Stargate     | web3icons, `tokens/branded/STG.svg`                                   | MIT License of the set                                                |
| Uniswap      | web3icons, `exchanges/branded/uniswap.svg`                            | MIT License of the set, see below                                     |
| Venus        | github.com/VenusProtocol/venus-protocol-interface, `android-chrome-192x192.png` | MIT License                                                 |

The sets are [web3icons](https://github.com/0xa3k5/web3icons) and [react-web3-icons](https://github.com/derodero24/react-web3-icons).

The license of a set covers the drawing. It does not give rights to the name and the logo as trademarks, which belong to their
owners. Kuncira shows them only to say which app a tile opens, and is not connected to any of them. Uniswap's own policy asks for
written permission before its logo is used. If an owner objects, take the logo out: without `logo` in the list, an app shows the
first letter of its name.

An app without a logo in the list keeps its letter until somebody opens it. From then on it shows the icon that the site gives to
browsers, which stays on the phone.
