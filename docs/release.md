# Building a release

`scripts/release.sh` builds the files of a release from a clean commit. The same commit always gives the same files, so anybody can check that a download matches the source.

| File | Contents |
|---|---|
| `kuncira-web-<version>.zip` | The web app, see [self-host.md](self-host.md) |
| `kuncira-android-<version>-arm64-v8a.apk` | The Android app for nearly every phone, signed with the release key |
| `kuncira-android-<version>-armeabi-v7a.apk` | The same for phones that run a 32-bit Android |
| `kuncira-android-<version>-universal.apk` | The same for every device, emulators included. Bigger, for people who are not sure |
| `*.sha256` | Checksums |

## What you need

The tools listed under "Run the checks" in the [README](../README.md), with JDK 25 and the Android SDK for the Android app. Without `ANDROID_HOME` only the web app is built.

On Ubuntu 26.04 one script installs them. On Windows, run `wsl --install` in PowerShell as administrator first, restart, and work in the Ubuntu window from then on. Clone the repository there, not under `/mnt/c`.

```bash
scripts/setup-ubuntu.sh
```

```bash
source ~/.kuncira-tools/env.sh
```

## The signing key

Android installs an update only when it is signed with the same key as the app on the phone. Whoever has the key can publish an update that empties wallets, and losing it means that nobody can ever update again. Create it once, on a computer you trust:

```bash
keytool -genkeypair -v -keystore ~/kuncira-release.p12 -storetype PKCS12 -alias kuncira -keyalg RSA -keysize 4096 -validity 20000 -dname "CN=Kuncira"
```

- The name after `CN=` is in every APK for everyone to read, and can never change. So it names the app, and no person.
- Keep two offline copies, in different places, and the password in another place. Open each copy once with the next command: it must show the same fingerprint.
- Never put it in this repository, in a chat, or on a build server.
- Publish the fingerprint of its certificate next to the downloads, so people can compare it. It is the line that starts with `SHA256:`.

```bash
keytool -list -v -keystore ~/kuncira-release.p12 -alias kuncira
```

- Put the same fingerprint into `sha256_cert_fingerprints` in `web/static/.well-known/assetlinks.json`, and commit it. Android gives the app a passkey only when <https://app.kuncira.kevincode.space> names the key that signed the app. `scripts/release.sh` stops when the fingerprint is missing.

## Build

```bash
export KUNCIRA_KEYSTORE=~/kuncira-release.p12 KUNCIRA_KEY_ALIAS=kuncira
```

```bash
read -rs KUNCIRA_KEYSTORE_PASSWORD && export KUNCIRA_KEYSTORE_PASSWORD
```

```bash
scripts/release.sh
```

The files appear in `release/`. Without a key the names of the APKs end in `-unsigned.apk`, and those are the ones to compare when you reproduce a build. All three have the same version code, so people can change from one to another without losing their wallet.

The optimizer R8 has its own version in `android/gradle.properties`, because the one that comes with the Android Gradle plugin 9.5.3 gave different results from one run to the next. After a change of that version, build the same commit several times and compare.

## Publish

1. Tag the commit and push the tag: `git tag v<version> && git push origin v<version>`.
2. Create a GitHub release for the tag with every file from `release/`, marked as a pre-release until an audit is done. Its text names the changes and the fingerprint of the certificate.
3. Put the version and the checksum of the web app's zip into `sites/kuncira-app/release.json` of the website's repository. <https://app.kuncira.kevincode.space> then serves exactly the files of that zip.
4. Before the first release, and after a change of the signing key, share the APKs only when <https://app.kuncira.kevincode.space/.well-known/assetlinks.json> answers with the fingerprint. Until then the app cannot create or restore a wallet with a passkey.

The web app keeps its address for good. Browsers store the wallet for one address, so at another one people would find an empty app and need their seed phrase. Passkeys belong to that address too, so the domain must never lapse: turn on automatic renewal and the transfer lock before the first release. It never goes to GitHub Pages: all projects of an account share one address there, and could read each other's storage.

## Before publishing

1. Raise `version` in `web/package.json`, and `versionName` and `versionCode` in `android/app/build.gradle.kts`.
2. Try the signed APK on a real phone: create a wallet with 12 words and one with a passkey, lock, unlock, scan a code, and send on Sepolia. Then delete the app, install it again, and restore the wallet from the passkey, there and in the web app. Fingerprint sensors, StrongBox and cameras cannot be tested automatically.
3. Plan for Google's [developer verification](https://developer.android.com/developer-verification). Since 30 September 2026 it covers apps from some app stores in Brazil, Indonesia, Singapore and Thailand. APKs that people download directly are not covered yet, but Google plans to extend it to all apps worldwide in 2027. Register the package name `space.kevincode.kuncira` and the signing key in the Android Developer Console before then.
