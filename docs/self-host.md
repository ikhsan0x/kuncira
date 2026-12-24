# Run the web app yourself

Kuncira for the web is a folder of static files. It has no server part, no database and no account, so you can run it on your own computer or on any static web host.

There is no release yet. Until there is one, build the files with `scripts/release.sh`, which writes them to `release/`.

## Check the download

Put the `.zip` and the `.sha256` file in the same folder.

Linux:

```bash
sha256sum -c kuncira-web-0.1.0.zip.sha256
```

macOS:

```bash
shasum -a 256 -c kuncira-web-0.1.0.zip.sha256
```

The answer must end in `OK`. The checksum shows that the file arrived whole. To also know that it came from this source code, build the same commit yourself: `scripts/release.sh` gives an identical file every time.

## On your own computer

You need Python 3. Unpack the zip, then start a local server in the folder that contains `kuncira-web`:

```bash
python3 -m http.server 8420 --bind 127.0.0.1 --directory kuncira-web
```

Open <http://127.0.0.1:8420> and choose **Install** in the browser's menu or address bar. After the first visit the app is stored in the browser, so you can stop the server and Kuncira still opens.

- Always use the same address and port. The browser keeps the wallet for that exact address, so `localhost:8420` or another port shows an empty app. Your wallet is not gone: go back to the old address.
- Do not open `index.html` by double-clicking it. Browsers let every local file share the same storage, so other files on your computer could read the wallet data. Kuncira does not run that way: you only see an empty page.
- Do not remove `--bind 127.0.0.1`, or others on your network can reach the server.

## On a web host

Upload the contents of `kuncira-web` to the root of a domain or subdomain that you use for nothing else. Two rules matter:

- **Use HTTPS.** Without it the browser turns off the encryption that Kuncira needs, and the app refuses to run.
- **Do not share the domain** with other apps. Pages on the same domain can read each other's storage. A subfolder does not work either.

The file `_headers` lists the recommended HTTP headers. Some hosts read it automatically. On others, set the same headers yourself. The content security policy is already inside `index.html`.

Whoever controls the host can change the files. Only use a host and an account that you trust with your coins.

## Wallets with a fingerprint

A wallet can also be made from a passkey, which the browser keeps in your password manager. Passkeys belong to the address of the app:

- Your own copy has its own passkeys. One from the official address does not work there, and the other way round. Between addresses, use the 12 words.
- Browsers make no passkeys for bare IP addresses. On `http://127.0.0.1:8420` you only see the way with 12 words.
- If you give up the domain, its passkeys are of no use to you any more, and the next owner could ask you for them. Write down the 12 words before that.

## Update

Check the new download, replace the files, and open Kuncira. It shows a notice when the new version is ready, and keeps running the old one until you agree. Your wallet stays in place.

## Back up

The files are not the wallet. Only the seed phrase restores your coins, or the passkey if you made the wallet from one, so keep the words on paper. Browsers can delete stored data, and Safari does so more readily than others.

## Browsers

The automated tests run in Chromium. Firefox and Safari have not been tested yet.
