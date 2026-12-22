#!/usr/bin/env bash
# Makes the two fonts of the Android app from Google Fonts, with only the characters the app needs, and the letters of the logo.
# Other characters, such as those in a token's name, come from the phone's own font. Needs Python 3.
set -euo pipefail
cd "$(dirname "$0")/.."

commit=ba5b6e57f9ba58c967fbe54dafb5eaa12fcc77c9
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
python3 -m venv "$work/venv"
"$work/venv/bin/pip" install --quiet --disable-pip-version-check fonttools==4.69.1

fetch() { # <path in google/fonts> <sha256> <file>
  curl -fsSL -o "$work/$3" "https://raw.githubusercontent.com/google/fonts/$commit/ofl/$1"
  echo "$2  $work/$3" | sha256sum --check --quiet
}
fetch 'plusjakartasans/PlusJakartaSans%5Bwght%5D.ttf' 89b3fb38aa0d275d7a731d0d817a4f1622b316b4d7fbdedcf02ee9099ff68bc8 sans.ttf
fetch 'jetbrainsmono/JetBrainsMono%5Bwght%5D.ttf' 48715a42ec242c21e9f02692891e147d022299a52e48d5e413e1a942193ffeda mono.ttf

fonts=android/app/src/main/res/font
# Latin letters of European languages and Indonesian, numbers of equal width, and common punctuation.
"$work/venv/bin/pyftsubset" "$work/sans.ttf" --output-file="$fonts/plus_jakarta_sans.ttf" --no-hinting --desubroutinize \
  --layout-features=kern,tnum,ccmp,locl,mark,mkmk,liga \
  --unicodes=U+0020-007E,U+00A0-017F,U+0218-021B,U+02C6-02DD,U+0300-0304,U+0306-030C,U+0323,U+0326-0328,U+2010-2015,U+2018-201E,U+2020-2022,U+2026,U+2030,U+2039,U+203A,U+20AC,U+2122,U+2190-2193,U+2212,U+FFFD
# Addresses, server names and API keys. No ligatures, so that every character is drawn as it is.
"$work/venv/bin/pyftsubset" "$work/mono.ttf" --output-file="$fonts/jetbrains_mono.ttf" --no-hinting \
  --layout-features= --unicodes=U+0020-007E,U+00A0,U+2026
"$work/venv/bin/python" tools/gen-letters.py "$work/sans.ttf" design/logo/letters.json
sha256sum "$fonts"/*.ttf design/logo/letters.json
