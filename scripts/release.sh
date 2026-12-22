#!/usr/bin/env bash
# Builds release/kuncira-web-<version>.zip and its SHA-256. The same commit always gives the same file.
set -euo pipefail
cd "$(dirname "$0")/.."

if [ -n "$(git status --porcelain)" ]; then
  echo "Commit or stash your changes first: a release must match a commit." >&2
  exit 1
fi
scripts/check.sh

version="$(node -p "require('./web/package.json').version")"
commit="$(git rev-parse --short=12 HEAD)"
(cd web && KUNCIRA_COMMIT="$commit" pnpm exec vite build --logLevel error)
mkdir -p release
name="kuncira-web-$version.zip"
SOURCE_DATE_EPOCH="$(git log -1 --format=%ct)" python3 - "$name" <<'PY'
import os, sys, time, zipfile
# Sorted names and one timestamp keep the archive identical on every computer.
stamp = time.gmtime(int(os.environ['SOURCE_DATE_EPOCH']))[:6]
files = sorted(os.path.join(d, f) for d, _, names in os.walk('web/build') for f in names)
with zipfile.ZipFile(os.path.join('release', sys.argv[1]), 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for path in files + ['LICENSE']:
        info = zipfile.ZipInfo('kuncira-web/' + os.path.relpath(path, 'web/build') if path != 'LICENSE' else 'kuncira-web/LICENSE', stamp)
        info.external_attr = 0o644 << 16
        info.compress_type = zipfile.ZIP_DEFLATED
        z.writestr(info, open(path, 'rb').read())
PY
(cd release && python3 -c "import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],'rb').read()).hexdigest() + '  ' + sys.argv[1])" "$name" | tee "$name.sha256")
echo "Built release/$name from commit $commit."
