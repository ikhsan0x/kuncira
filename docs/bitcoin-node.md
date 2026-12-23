# A private Bitcoin or Litecoin network for tests

The tests use a small stand-in for the servers of Bitcoin and Litecoin, `web/e2e/bitcoin.ts`. It checks every transaction itself, with another library than the apps. To let the official software check them too, download [Bitcoin Core](https://bitcoincore.org/en/download/) and compare its checksum. We tested with version 32.1. For Litecoin, use [Litecoin Core](https://litecoin.org/) 0.21.5.8 and `KUNCIRA_LITECOIN_CORE`. Nothing has to be installed or configured, and no blocks are downloaded.

Then name the program when you run the tests. They start it on a private chain in a temporary folder, and stop it at the end:

```bash
cd web && KUNCIRA_BITCOIN_CORE=<bitcoin>/bin/bitcoind pnpm vitest run tests/bitcoin.test.ts
```

```bash
cd web && KUNCIRA_LITECOIN_CORE=<litecoin>/bin/litecoind pnpm vitest run tests/litecoin.test.ts
```

```bash
cd android && KUNCIRA_BITCOIN_CORE=<bitcoin>/bin/bitcoind ./gradlew :core:test --tests '*BitcoinTest'
```

```bash
cd android && KUNCIRA_LITECOIN_CORE=<litecoin>/bin/litecoind ./gradlew :core:test --tests '*LitecoinTest'
```

On a private chain, addresses begin with `bcrt1` or `rltc1`. Transactions do not contain addresses, only output scripts, and those are the same on every network. That is why the tests can use the wallet exactly as it works on the main network.

To try the apps with your own server, run a block explorer with the Esplora interface, such as [mempool](https://github.com/mempool/mempool) or [electrs](https://github.com/Blockstream/electrs), or with that of [Blockbook](https://github.com/trezor/blockbook), whose address ends with `/api/v2`. Enter the address under **Settings, Network servers**.
