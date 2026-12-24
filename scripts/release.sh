#!/usr/bin/env bash
# Builds the web app as release/kuncira-web-<version>.zip and, when ANDROID_HOME is set, the Android app as three APKs.
# The same commit always gives the same files. docs/release.md explains the signing key.
set -euo pipefail
cd "$(dirname "$0")/.."

if [ -n "$(git status --porcelain)" ]; then
  echo "Commit or stash your changes first: a release must match a commit." >&2
  exit 1
fi
android=false
if [ -n "${ANDROID_HOME:-}" ]; then android=true; fi
version="$(node -p "require('./web/package.json').version")"
if $android && ! grep -q "versionName = \"$version\"" android/app/build.gradle.kts; then
  echo "The versions in web/package.json and android/app/build.gradle.kts differ." >&2
  exit 1
fi
if $android && [ -n "${KUNCIRA_KEYSTORE:-}" ]; then
  # Android gives the app the passkeys of the web app only when the web app names the key that signed it.
  certificate="$(mktemp)"
  trap 'rm -f "$certificate"' EXIT
  if ! keytool -exportcert -keystore "$KUNCIRA_KEYSTORE" -alias "$KUNCIRA_KEY_ALIAS" -storepass:env KUNCIRA_KEYSTORE_PASSWORD >"$certificate"; then
    cat "$certificate" >&2 # keytool prints its errors here
    exit 1
  fi
  signer="$(python3 -c "import hashlib, sys; print(hashlib.sha256(open(sys.argv[1], 'rb').read()).digest().hex(':').upper())" "$certificate")"
  links=web/static/.well-known/assetlinks.json
  if ! node -e "process.exit(JSON.parse(fs.readFileSync(process.argv[1])).some((l) => l.target.sha256_cert_fingerprints.includes(process.argv[2])) ? 0 : 1)" "$links" "$signer"; then
    echo "$links does not name this signing key, so wallets from a passkey would not work in the app." >&2
    echo "Add this fingerprint to its sha256_cert_fingerprints and commit it: \"$signer\"" >&2
    exit 1
  fi
fi
if $android; then scripts/check.sh --android; else scripts/check.sh; fi

commit="$(git rev-parse --short=12 HEAD)"
(cd web && KUNCIRA_COMMIT="$commit" pnpm exec vite build --logLevel error)
mkdir -p release
# Files of an earlier build must not end up in this release.
rm -f release/kuncira-*.zip release/kuncira-*.apk release/kuncira-*.sha256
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
checksum() { (cd release && python3 -c "import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],'rb').read()).hexdigest() + '  ' + sys.argv[1])" "$1" | tee "$1.sha256"); }
checksum "$name"
if $android; then
  (cd android && KUNCIRA_COMMIT="$commit" ./gradlew --console=plain -q :app:clean :app:assembleRelease)
  unsigned=""
  if [ -z "${KUNCIRA_KEYSTORE:-}" ]; then
    unsigned="-unsigned"
    echo "No signing key: set KUNCIRA_KEYSTORE to build APKs that phones accept."
  fi
  for kind in arm64-v8a armeabi-v7a universal; do
    apk="kuncira-android-$version-$kind$unsigned.apk"
    cp "android/app/build/outputs/apk/release/app-$kind-release$unsigned.apk" "release/$apk"
    checksum "$apk"
  done
fi
echo "Built from commit $commit."
