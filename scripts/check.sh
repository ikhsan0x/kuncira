#!/usr/bin/env bash
# Runs every check in the repository. Add --online to compare shared/networks.json with the live chains.
set -euo pipefail
cd "$(dirname "$0")/.."

want="$(cat .node-version)"
have="$(node --version 2>/dev/null | tr -d v || true)"
if [ "$have" != "$want" ]; then
  echo "Node.js $want is required, found ${have:-none}." >&2
  exit 1
fi
command -v pnpm >/dev/null || { echo "pnpm is required: https://pnpm.io/installation" >&2; exit 1; }

(cd tools && pnpm install --frozen-lockfile --ignore-scripts --silent)
node tools/check-static.mjs
node tools/gen-vectors.mjs --check
node tools/verify-vectors.mjs
if [ "${1:-}" = "--online" ]; then node tools/check-networks.mjs; fi
echo "All checks passed."
