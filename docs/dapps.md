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

A logo is in the app only where its owner allows it: with terms for the brand, or because the project publishes the file in a
repository under a free license. The others show the first letter of their name, until somebody opens the app. From then on they
show the icon that the site gives to browsers, which stays on the phone.

| App         | File from                                                    | Allowed by                                                            |
| ----------- | ------------------------------------------------------------ | --------------------------------------------------------------------- |
| Aave        | github.com/aave/interface, `public/favicon-192.png`          | aave.com/brand: use on websites and promotional materials, unmodified |
| Compound    | github.com/compound-finance/palisade, the mark in `compound-logo.svg` | GPL-3.0                                                      |
| CoW Swap    | github.com/cowprotocol/cowswap, `android-chrome-192x192.png` | GPL-3.0                                                               |
| Curve       | github.com/curvefi/curve-assets, `branding/logo.png`         | Its README: for any website that wishes to use it                     |
| ENS         | github.com/ensdomains/ens-app-v3, `android-chrome-192x192.png` | MIT License                                                         |
| Jumper      | github.com/jumperexchange/jumper-exchange, `logo-192x192.png` | GPL-3.0                                                              |
| Lido        | github.com/lidofinance/ethereum-staking-widget, `favicon-192x192.png` | GPL-3.0                                                      |
| Morpho      | github.com/morpho-org/morpho-lite-apps, `apps/lite/public/favicon.svg` | Its brand guidelines: to show that something works with Morpho |
| Relay       | github.com/relayprotocol/relay-kit, `relay-mark.svg`         | MIT License                                                           |
| Revoke.cash | github.com/RevokeCash/brand-assets, `revoke-mark-filled-brand.svg` | Its guidelines: for tiles of partners                           |
| Venus       | github.com/VenusProtocol/venus-protocol-interface, `android-chrome-192x192.png` | MIT License                                        |

Uniswap allows its logo only with written permission, so its entry has a letter. The names and logos belong to their owners.
Kuncira is not connected to any of them.
