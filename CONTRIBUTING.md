# Contributing

Thank you for helping. Kuncira handles people's money, so changes are kept small and easy to review.

## Before you open a pull request

1. Read [docs/threat-model.md](docs/threat-model.md). Its rules are requirements.
2. Install the Node.js version in `.node-version` and [pnpm](https://pnpm.io/installation).
3. Run `scripts/check.sh`. If you changed `shared/networks.json`, run `scripts/check.sh --online` and link the issuer's or Chainlink's official page for each new address.

## Rules

- Write code comments in English.
- Pin dependencies to an exact, stable version. A new dependency needs a reason, and its license must be compatible with GPL-3.0.
- Do not edit the official BIP-39 and BIP-32 vectors. For the others, change `tools/gen-vectors.mjs` and run it.
- Never commit a real seed phrase, private key, API key or signing key.

## License of your contribution

By opening a pull request you confirm that you wrote the change or have the right to submit it, and you agree to two things:

1. Your contribution is licensed under GPL-3.0, like the rest of Kuncira.
2. You allow the maintainer of Kuncira to grant additional permissions under section 7 of GPL-3.0 that cover your contribution. This keeps two doors open: publishing in app stores whose terms conflict with the GPL, and linking with a library whose license does.

You keep the copyright to your work.
