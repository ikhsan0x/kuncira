# The tests on the website

Visitors of [the website](https://kuncira.kevincode.space/#live) can press a button and run a part of Kuncira's tests in their own browser. The button loads one file, `live-test.js`. This page explains what it does and how to check that it came from this source code.

## What it does

- It runs the wallet's own code for addresses and signatures, `web/src/lib/vault/signers.ts`, on the published phrases in `shared/test-vectors/`.
- It compares every result with the one that the official libraries of each blockchain gave. `tools/verify-vectors.mjs` confirms those with a second library.
- It also tries transfers that the wallet must refuse, such as one from another account.
- An error counts as a wrong answer.

It never asks for a phrase, and it contacts no server. It covers addresses, signatures and refusals. The full tests, which also use local blockchains and dishonest servers, need this repository: see "Run the checks" in the [README](../README.md).

## Rebuild the file

The website shows the commit and the SHA-256 checksum of its file. Build the same commit. You need [pnpm](https://pnpm.io/installation) and the Node.js version in `.node-version`:

```bash
git clone https://github.com/ikhsan0x/kuncira && cd kuncira && git checkout <commit>
```

```bash
cd web && pnpm install --frozen-lockfile --ignore-scripts && pnpm exec vite build --config vite.live-test.config.ts
```

```bash
sha256sum dist/live-test.js
```

The checksum must be the same as on the website. `tools/export-site.mjs` tests this in a new clone before it writes the file for the website. The file is not compressed or shortened, so it can also be read as it is.
