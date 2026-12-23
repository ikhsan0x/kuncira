# A private TRON network for tests

The tests normally use stand-ins for TRON's servers. To send real transactions without real money, run a node of the official software, [java-tron](https://github.com/tronprotocol/java-tron), on your own computer. We tested with version 4.8.3.

You need Java 8, because java-tron does not run on newer versions on x86 computers. Build the node from its source:

```bash
git clone --depth 1 --branch GreatVoyage-v4.8.3 https://github.com/tronprotocol/java-tron
```

```bash
cd java-tron && ./gradlew :framework:buildFullNodeJar -x test
```

Then start the network from this repository. It takes about two minutes, because mainnet's fees need a vote.

```bash
node tools/tron-node.mjs <java 8> <java-tron>/framework/build/libs/FullNode.jar <java-tron>/framework/src/main/resources/config.conf
```

The program prints a line that starts with `export`. Run that line in another terminal, and then the tests:

```bash
cd web && pnpm vitest run tests/tron-node.test.ts
```

```bash
cd android && ./gradlew :core:test --tests '*TronTest'
```

They create a new wallet, activate its address, and send TRX and tokens until nothing is left. After every step the fee must be what the network really took.
