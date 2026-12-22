# Kuncira

Open-source, self-custodial crypto wallet. Your keys, your coins.

The name comes from *kunci*, the Indonesian word for "key".

## Status

Kuncira is at the very start of development. There is no working wallet and no release yet, so any download that claims to be Kuncira is not ours.

Planned for the first version: a web app that installs, opens offline and can be self-hosted, and a native Android app. Both support Ethereum, Base, Arbitrum, Optimism, Polygon and BNB Chain, in Indonesian and English.

## Stay safe

- This repository is the official source for Kuncira.
- Nobody from this project will ever ask for your seed phrase or private keys.
- The phrases and private keys in `shared/test-vectors` are public. Never send funds to them.

## What is here

| Path | Contents |
|---|---|
| `design/tokens.json` | Colors, type and sizes shared by web and Android |
| `shared/networks.json` | Built-in networks, tokens and price feeds |
| `shared/test-vectors/` | Results that both apps must reproduce exactly |
| `docs/threat-model.md` | What Kuncira protects, what it cannot, and the rules for the code |
| `docs/account-key.md` | How an address becomes the shape of a key |
| `tools/`, `scripts/` | Checks for all of the above |

## Run the checks

You need the Node.js version in `.node-version` and [pnpm](https://pnpm.io/installation).

```bash
scripts/check.sh
```

Add `--online` to compare the network list with the live chains.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).

## License

Kuncira is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
