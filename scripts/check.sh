#!/usr/bin/env bash
# Runs the checks in this repository.
#   --online  also compares shared/networks.json and the app with the live chains
#   --e2e     also tests the built web app in Chromium (set CHROMIUM_PATH to use an installed browser)
#   --android also tests the Android app and runs Android lint (needs JDK 25 and ANDROID_HOME)
set -euo pipefail
cd "$(dirname "$0")/.."

online=false; e2e=false; android=false
for option in "$@"; do
  case "$option" in
    --online) online=true ;;
    --e2e) e2e=true ;;
    --android) android=true ;;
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
node tools/gen-strings.mjs --check
node tools/gen-logo.mjs --check
node tools/gen-vectors.mjs --check
node tools/verify-vectors.mjs
(
  cd web
  node scripts/licenses.mjs --check
  pnpm exec svelte-kit sync
  pnpm exec svelte-check --fail-on-warnings --output human
  pnpm exec vitest run --reporter=dot
  pnpm exec vite build --logLevel error
  pnpm exec vite build --config vite.live-test.config.ts --logLevel error
)
if $online; then
  node tools/check-networks.mjs
  (cd web && KUNCIRA_LIVE=1 pnpm exec vitest run tests/live.test.ts --reporter=dot)
fi
if $e2e; then (cd web && pnpm exec playwright test); fi
if $android; then
  # The local chains come from the web app's packages.
  export KUNCIRA_ANVIL="${KUNCIRA_ANVIL:-$(cd web && node -e "
    const { createRequire } = require('node:module')
    const anvil = createRequire(process.cwd() + '/package.json').resolve('@foundry-rs/anvil/package.json')
    console.log(createRequire(anvil).resolve('@foundry-rs/anvil-' + process.platform + '-' + (process.arch === 'x64' ? 'amd64' : 'arm64') + '/bin/anvil'))")}"
  if $online; then export KUNCIRA_LIVE=1; fi
  (cd android && ./gradlew --console=plain -q :core:test :app:testDebugUnitTest :app:lintDebug)
fi
echo "All checks passed."
