#!/usr/bin/env bash
# Installs what scripts/release.sh needs on Ubuntu 26.04 (x64), also inside WSL on Windows.
# Java comes from Ubuntu, and the other tools go to ~/.kuncira-tools. docs/release.md explains when to use it.
set -euo pipefail
cd "$(dirname "$0")/.."

node_sha256=382e7f8a496c242fcfa2063d23d7904cb5b0629a6cb059e26548f047511e41ae # of the version in .node-version
sdk_tools=17093898
sdk_tools_sha256=c71a5ad028f8cd0ed744b0876beb0007f93d082a7ba3e215685bb2b6420da9d3

if [ "$(uname -sm)" != "Linux x86_64" ]; then
  echo "This script is for Linux on an x64 computer." >&2
  exit 1
fi
sudo apt-get update -qq
sudo apt-get install -y -qq --no-install-recommends ca-certificates curl git openjdk-25-jdk-headless python3 unzip xz-utils

tools="$HOME/.kuncira-tools"
downloads="$(mktemp -d)"
trap 'rm -rf "$downloads"' EXIT
fetch() { # url, checksum, file
  curl --fail --silent --show-error --location --output "$downloads/$3" "$1"
  echo "$2  $downloads/$3" | sha256sum --check --quiet || { echo "$1 is not the file that this script expects." >&2; exit 1; }
}
rm -rf "$tools"
mkdir -p "$tools/node" "$tools/sdk"

echo "Node.js and pnpm ..."
node="$(cat .node-version)"
fetch "https://nodejs.org/dist/v$node/node-v$node-linux-x64.tar.xz" "$node_sha256" node.tar.xz
tar -xf "$downloads/node.tar.xz" -C "$tools/node" --strip-components=1
export PATH="$tools/node/bin:$PATH"
npm install --global --loglevel error "$(node -p "require('./web/package.json').packageManager")"

echo "Android SDK ..."
fetch "https://dl.google.com/android/repository/commandlinetools-linux-${sdk_tools}_latest.zip" "$sdk_tools_sha256" sdk.zip
unzip -q "$downloads/sdk.zip" -d "$downloads"
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
sdkmanager() { "$downloads/cmdline-tools/bin/sdkmanager" --sdk_root="$tools/sdk" "$@"; }
sdkmanager --licenses # shows Google's terms and asks for a yes
sdkmanager "platforms;android-37.2" "build-tools;37.0.0" >/dev/null

cat >"$tools/env.sh" <<END
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$tools/sdk
export PATH=$tools/node/bin:\$PATH
END
echo "Done. Run this in every new terminal: source ~/.kuncira-tools/env.sh"
