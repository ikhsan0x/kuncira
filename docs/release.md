# Building a release

`scripts/release.sh` builds the files of a release from a clean commit. The same commit always gives the same files, so anybody can check that a download matches the source.

| File | Contents |
|---|---|
| `kuncira-web-<version>.zip` | The web app, see [self-host.md](self-host.md) |
| `kuncira-android-<version>.apk` | The Android app, signed with the release key |
| `*.sha256` | Checksums |

## What you need

The tools listed under "Run the checks" in the [README](../README.md), with JDK 25 and the Android SDK for the Android app. Without `ANDROID_HOME` only the web app is built.

## The signing key

Android installs an update only when it is signed with the same key as the app on the phone. Whoever has the key can publish an update that empties wallets, and losing it means that nobody can ever update again. Create it once, on a computer you trust:

```bash
keytool -genkeypair -v -keystore ~/kuncira-release.p12 -storetype PKCS12 -alias kuncira -keyalg RSA -keysize 4096 -validity 20000
```

- Keep two offline copies, in different places, and the password in another place.
- Never put it in this repository, in a chat, or on a build server.
- Publish the fingerprint of its certificate next to the downloads, so people can compare it:

```bash
keytool -list -v -keystore ~/kuncira-release.p12 -alias kuncira
```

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

The files appear in `release/`. Without a key the APK is called `kuncira-android-<version>-unsigned.apk`, and it is the one to compare when you reproduce a build. R8 only removes unused code. Its optimizer stays off, because it gives slightly different results from one run to the next.

## Before publishing

1. Raise `version` in `web/package.json`, and `versionName` and `versionCode` in `android/app/build.gradle.kts`.
2. Try the signed APK on a real phone: create a wallet, lock, unlock, scan a code, and send on Sepolia. Fingerprint sensors, StrongBox and cameras cannot be tested automatically.
3. Plan for Google's [developer verification](https://developer.android.com/developer-verification). Since 30 September 2026 it covers apps from some app stores in Brazil, Indonesia, Singapore and Thailand. APKs that people download directly are not covered yet, but Google plans to extend it to all apps worldwide in 2027. Register the package name `org.kuncira.wallet` and the signing key in the Android Developer Console before then.
