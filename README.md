<picture>
  <source media="(prefers-color-scheme: dark)" srcset="design/logo/kuncira-dark.svg">
  <img src="design/logo/kuncira.svg" alt="Kuncira" height="64">
</picture>

Open-source, self-custodial crypto wallet. Your keys, your coins.

**Website:** <https://kuncira.kevincode.space>, with tests that you can run in your browser, the [terms](https://kuncira.kevincode.space/terms) and the [privacy policy](https://kuncira.kevincode.space/privacy).

The name comes from *kunci*, the Indonesian word for "key".

## Status

Kuncira is in development. The web app and the Android app work, but they have not been audited, so use them only with test coins for now.

- **Web app:** <https://app.kuncira.kevincode.space>
- **Android app:** the APKs on the [releases page](https://github.com/ikhsan0x/kuncira/releases). Any other download that claims to be Kuncira is not ours.

The web app installs, opens offline and can be self-hosted. The Android app is native, needs Android 11 or newer, and keeps the wallet behind the phone's fingerprint or screen lock. A new wallet starts with 12 words on paper, or with a passkey that a password manager such as Google Password Manager or iCloud Keychain syncs to the user's other devices. On Android, passkeys need Android 14. Both connect to websites that use [Jabat](https://github.com/ikhsan0x/jabat), to log in, sign messages, pay and use contracts, and try every call out first, to show what would leave and arrive. The Android app also has a browser for apps such as Aave, with [a list of checked addresses](docs/dapps.md). Both support Ethereum, Base, Arbitrum, Optimism, Polygon, BNB Chain, Avalanche, HyperEVM, Plasma, Monad, TRON, Solana, Bitcoin, Litecoin, Dogecoin, XRP Ledger, Sui and TON, in Indonesian and English.

## Stay safe

- This repository is the official source for Kuncira, <https://kuncira.kevincode.space> is its website, and <https://app.kuncira.kevincode.space> is the wallet itself. The website has nothing to type into.
- Nobody from this project will ever ask for your seed phrase or private keys.
- The phrases and private keys in `shared/test-vectors` are public. Never send funds to them.

## What is here

| Path | Contents |
|---|---|
| `design/tokens.json` | Colors, type and sizes shared by web and Android |
| `design/logo/` | The logo as SVG files, see [docs/logo.md](docs/logo.md) |
| `shared/networks.json` | Built-in networks, tokens and price feeds |
| `shared/test-vectors/` | Results that both apps must reproduce exactly |
| `docs/threat-model.md` | What Kuncira protects, what it cannot, and the rules for the code |
| `docs/dapps.md` | Which apps the browser lists, and where their addresses and logos come from |
| `docs/account-key.md` | How an address becomes the shape of a key |
| `docs/logo.md` | The geometry of the logo, and how to use it |
| `docs/self-host.md` | How to run the web app yourself |
| `docs/live-test.md` | The tests that visitors of the website can run, and how to rebuild their file |
| `docs/tron-node.md` | How to test with real transfers on a private TRON network |
| `docs/bitcoin-node.md` | How to test with real transfers on a private Bitcoin, Litecoin, Dogecoin or XRP network |
| `web/` | The web app: SvelteKit, built as static files |
| `android/core/` | Keys, transactions and network access in Kotlin, without Android |
| `android/app/` | The Android app: Android Keystore and Jetpack Compose |
| `tools/`, `scripts/` | Checks and the release build |

## Run the checks

You need the Node.js version in `.node-version` and [pnpm](https://pnpm.io/installation).

```bash
scripts/check.sh
```

Add `--online` to compare the network list with the live chains, and `--e2e` to test the built web app in Chromium against local chains. The browser tests need Python 3 and a browser: install one with `pnpm exec playwright install chromium` in `web/`, or set `CHROMIUM_PATH`.

For the Android app you also need JDK 25 and the Android SDK, with `ANDROID_HOME` set. `scripts/check.sh --android` then runs its tests and Android lint.

## Work on the web app

```bash
cd web && pnpm install && pnpm dev
```

To try transfers without real money, turn on **Show test networks** in the settings and use Sepolia, TRON Nile, Solana Devnet, Bitcoin Testnet4, Dogecoin Testnet, XRP Ledger Testnet, Sui Testnet or TON Testnet.

## Work on the Android app

```bash
cd android && ./gradlew :app:installDebug
```

The first start asks for a wallet, so the phone or emulator needs a screen lock. [docs/release.md](docs/release.md) explains how to build and sign a release.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).

## License

Kuncira is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
