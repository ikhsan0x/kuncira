Contract code used only on the local test chains, copied from Ethereum with `eth_getCode`.

- `multicall3.hex`: Multicall3 at 0xcA11bde05977b3631167028862bE2a173976CA11, MIT license.
- `weth9.hex`: WETH9 at 0xC02aaA39b223FE8D0A0e5C4F27eAD9083C756Cc2, GPL-3.0-or-later license. It stands in for any ERC-20 token.
- `permit2.hex`: Permit2 at 0x000000000022D473030F116dDEE9F6B43aC78BA3, MIT license.

Contracts of our own, compiled from `contracts.sol` with solc 0.8.30 (optimizer with 200 runs, EVM version `paris`, no metadata). The files hold the code as it is on a chain, not the code that deploys it.

- `shop.hex`: `Shop`, an exchange that can also steal, or behave only while it is tried out.
- `trickster.hex`: `Trickster`, a thief that notices when somebody looks at balances, or that hides what a call does.
- `collection.hex`: `Collection`, NFTs with nothing but the standard functions.
- `hybrid.hex`: `Hybrid`, NFTs that are a token at the same time.
