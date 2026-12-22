#!/usr/bin/env bash
# Runs the checks in this repository.
#   --online  also compares shared/networks.json and the app with the live chains
#   --e2e     also tests the built web app in Chromium (set CHROMIUM_PATH to use an installed browser)
set -euo pipefail
cd "$(dirname "$0")/.."

online=false; e2e=false
for option in "$@"; do
  case "$option" in
    --online) online=true ;;
    --e2e) e2e=true ;;
    *) echo "Unknown option: $option" >&2; exit 2 ;;
  esac
done

want="$(cat .node-version)"
have="$(node --version 2>/dev/null | tr -d v || true)"
if [ "$have" != "$want" ]; then
  echo "Node.js $want is required, found ${have:-none}." >&2
  exit 1
fi
command -v pnpm >/dev/null || { echo "pnpm is required: https://pnpm.io/installation" >&2; exit 1; }

(cd tools && pnpm install --frozen-lockfile --ignore-scripts --silent)
(cd web && pnpm install --frozen-lockfile --ignore-scripts --silent)
node tools/check-static.mjs
node tools/gen-tokens.mjs --check
node tools/gen-vectors.mjs --check
node tools/verify-vectors.mjs
(
  cd web
  node scripts/licenses.mjs --check
  pnpm exec svelte-kit sync
  pnpm exec svelte-check --fail-on-warnings --output human
  pnpm exec vitest run --reporter=dot
  pnpm exec vite build --logLevel error
)
if $online; then
  node tools/check-networks.mjs
  (cd web && KUNCIRA_LIVE=1 pnpm exec vitest run tests/live.test.ts --reporter=dot)
fi
if $e2e; then (cd web && pnpm exec playwright test); fi
echo "All checks passed."
