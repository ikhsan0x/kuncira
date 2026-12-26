# Threat model

This document says what Kuncira protects, what it cannot protect, and the rules the code must follow. It is written before the wallet code, so the rules marked **must** are requirements. Changing one needs a reason in the pull request.

## What we protect

1. The seed phrase and every key derived from it.
2. The user's intent: what is signed is exactly what the confirmation screen showed.
3. The user's privacy, as far as a public blockchain allows.

## Creating a wallet

The whole wallet is only as strong as the random number behind the seed phrase. A weak generator loses funds silently, sometimes years later, so these rules have no exceptions. A wallet from a passkey gets its secret in another way, which has [its own rules](#a-wallet-from-a-passkey).

- Entropy **must** come from the system's cryptographic generator and nothing else: `crypto.getRandomValues` on the web, and `SecureRandom()` with no arguments on Android.
- The default is 128 bits (12 words). Users can choose 256 bits (24 words). Less than 128 bits **must not** be possible.
- If the generator is missing, throws, or returns an all-zero buffer or the same buffer twice, wallet creation **must** stop with an error. There is no fallback.
- `Math.random`, `kotlin.random`, `java.util.Random`, a seeded `SecureRandom` and similar sources are banned in the whole codebase, tests included. `scripts/check.sh` fails if one appears.
- Entropy **must not** be mixed with home-made sources such as touch movement, time or device data, and a phrase invented by a person **must not** be accepted as a way to create a wallet. They add code to audit, not security.
- Entropy is generated on the user's device, at the moment the wallet is created. It is never sent, logged, or placed in a crash report.
- Publicly known phrases, such as those in `shared/test-vectors`, **must** be refused on import in release builds, because bots empty those addresses within seconds.
- Mnemonic encoding follows BIP-39 and is tested against the official vectors.

## A wallet from a passkey

People can also create a wallet with their fingerprint. The app then asks the password manager of the device, such as Google Password Manager or iCloud Keychain, for a new passkey. The password manager syncs it to the user's other devices in encrypted form, so it is a backup in the cloud, without a server of ours.

A passkey can answer a question with a secret of 32 bytes that is always the same (the PRF extension of WebAuthn). The wallet is made from two values:

- the **secret**, which comes from a random key inside the passkey. The password manager makes that key, not Kuncira;
- the **handle**, 64 bytes from the system's cryptographic generator on this device, kept inside the passkey as its user ID.

HKDF-SHA256 (RFC 5869), with the secret as key material and the handle as salt, gives 16 bytes under the name `kuncira/1/phrase`. They become 12 words as in BIP-39, so the wallet can be written down and works in other apps. On the web it also gives the key `kuncira/1/vault` for the stored settings.

This is the one exception to the rules above: the generator behind the secret is the password manager's. The handle makes sure that the app's own randomness is part of every wallet, but it **must not** be counted on alone, because password managers do not treat it as a secret.

- The secret **must** be exactly 32 bytes and not all the same. Without it no wallet is made, and there is no fallback.
- The answer **must** belong to the app's own address, and say that the user was checked by fingerprint, face or screen lock.
- The passkey **must** be one that can be backed up. One that stays on a single device is refused. While it is not in the cloud yet, the app says so.
- A new passkey **must** be read once more before the wallet is made, and give the same secret. Otherwise nobody would notice until the day of the restore.
- Question, names and lengths **must never** change. Another value would open another, empty wallet. `shared/test-vectors/passkey.json` keeps both apps on the same ones.
- The secret, the handle and the words are never sent anywhere by the app.
- On Android the app talks to the password manager through the system, which can do that since Android 14. On older phones only the way with 12 words exists, because the other one needs a closed library from Google.
- When a new passkey is refused, the app says that no wallet belongs to it. Android and some browsers do not let an app delete a passkey.
- Passkeys belong to one address, `app.kuncira.kevincode.space`, for good. Whoever controls that address can ask users for their passkeys, so the domain **must never** lapse, and the address serves nothing but the released web app.

The 12 words can be written down later. Until the user has done so and was tested on them, a reminder stays among the notifications, and the bell on the first screen of the Android app counts it. While the passkey is on this device only, losing the device loses the wallet, so a line on the first screen itself **must** say so as well. The web app shows the reminder on its first screen. While they are being written down, the words stay visible for up to five minutes, and the Android app does not lock in that time. They disappear at once when the user leaves the app.

## Keeping the seed phrase

| | Web app | Android |
|---|---|---|
| Encryption | AES-256-GCM, with a key derived from the password by Argon2id | AES-256-GCM, with a key that cannot leave Android Keystore |
| Unlock | Password, at least 12 characters and not an obvious one | Fingerprint or screen lock, required for every use of the key |
| Auto-lock | 5 minutes | 1 minute |
| Extra | Decrypted only inside a Web Worker | Screenshots blocked on seed screens, backups disabled, StrongBox when available |
| With a passkey | Nothing that could open the wallet is stored. The passkey gives the secret again at every unlock | Only creates or restores the wallet. After that, everything in this column applies |
| Between uses | The seed phrase stays in the worker until the wallet locks | The seed phrase is not kept in memory. Opening, sending and showing it each decrypt it again |

- A new random salt and a new random nonce **must** be used for every encryption.
- The receive address stays hidden until the user has verified the written seed phrase, or until a new passkey has proven that it restores the wallet. Phones break, and Safari can delete site data.
- WebAuthn does not work inside a Web Worker, so the secret of a passkey passes through the page on its way to the vault, like a typed password. The page erases its copy at once.
- Decrypted secrets are kept for the shortest time possible and overwritten where the platform allows it. JavaScript strings cannot be reliably erased, so a running, unlocked web app has to be treated as exposed to anything that can read its memory.

- On the web, accounts, tokens, history and API keys are encrypted together with the seed phrase. Only the language, the theme and the auto-lock time are stored in the open. On Android they have their own Keystore key that does not ask for the user, because they hold no secret that can move coins.
- Removing the screen lock of an Android phone destroys the key, so the wallet has to be restored with the seed phrase or the passkey. The app explains this when the wallet is created.
- Only one browser tab can have the wallet open, so that two tabs never overwrite each other's data.

## Signing

- The confirmation screen **must** show the full recipient address, the network, the amount, the fee and the total, all taken from the bytes that will be signed.
- Transactions **must** match `transactions.json`, `tron.json`, `solana.json`, `bitcoin.json`, `litecoin.json`, `dogecoin.json`, `xrp.json`, `sui.json` and `ton.json` in `shared/test-vectors/` byte for byte on both platforms.
- Transactions are always built on the device. A transaction that a server offers, as TRON nodes do, **must never** be signed.
- Before signing, the bytes are decoded and encoded again, and the result **must** be the same. Anything but a plain transfer of a coin or a token is refused, by the page and again by the part that holds the keys. Only the requests of apps may be something else, and they go through ways of their own, described below. Neither way accepts what belongs to the other.
- An address of another kind of network **must** be refused, and the app says which kind it is.
- Addresses of Solana and Sui have no checksum. An address that no wallet can have, or that belongs to a program, **must** be refused, and an address that was never used gets a warning.
- A Solana transaction is valid for about half a minute, so the app refers to a newer block right before it signs. Nothing else in the reviewed transaction **may** change, and the app compares the bytes to make sure.
- A transaction of Bitcoin, Litecoin or Dogecoin does not say how much its inputs hold, and on Dogecoin not even the signature covers it, so a server could hide a very high fee. The app therefore takes along every earlier transaction in full. Its hash is part of the new transaction, and the amounts are read from it.
- The lock time of a Bitcoin transaction **must** be zero. With a height that a server names, a dishonest one could make the transaction valid only much later, and pass it on then. A transfer that no server has known for 14 days counts as failed, although somebody who kept it could still pass it on until its coins are spent.
- Change **must** return to a key of the same account, and the vault derives that key itself before it signs. The position of the change is chosen with the system's cryptographic generator, so that it does not stand out.
- Bitcoin that others have sent is spent only after it is in a block, because the sender could still take it back.
- Newly mined coins wait for 100 blocks before the app spends them, on Dogecoin for 240, and coins that come out of Litecoin's private side (MWEB) for 6, because nodes refuse them earlier.
- A Taproot address that no key can exist for **must** be refused.
- Older Litecoin addresses can begin with `3`, exactly like those of Bitcoin. They **must** be refused, because coins that are sent on the wrong one of the two networks can be lost. The same address can also be written with `M`.
- On TON, every owner has a separate account for each token, and a server could name the wrong one, so that another token leaves the wallet. The app therefore computes the token account itself, from the owner, the token and the code of its accounts. Tokens whose accounts it cannot compute **must** be refused.
- A TON wallet has a number inside, which is part of every signature. It **must** differ between the main and the test network. Otherwise somebody could repeat a transfer of test coins with real ones.
- A TON transfer names the end of its validity, ten minutes after the network's own time, and a counter that works only once. The app asks every server for the counter and uses the lowest one. So a dishonest server cannot hold a transfer back, call it refused, and pass it on after the user has sent it again.
- A payment on the XRP Ledger does not name its network, so somebody could repeat one of test coins with real ones. Accounts on the test network therefore use other keys.
- A payment on the XRP Ledger names the last ledger that can take it, about ten minutes ahead, and a number that works only once. The app asks every server for both and uses the lowest ones, for the same reason as on TON. A lost payment counts as failed only when every server has all ledgers that could have taken it.
- The XRP Ledger tries every payment before it is signed, without carrying it out. The app refuses to send without a destination tag when the recipient requires one.
- A transfer on Sui names the coin objects that it uses, but not what kind of coin they are, so a server could name a more valuable one. The app therefore cuts the amount off with a call that names the kind of coin, and the network refuses the transfer when it does not fit.
- A transfer on Sui works only until the end of a named day. Until its result is known, or that day is over on every server, the app **must not** prepare another one, because a server that hides the first could make both work.
- SUI and tokens on Sui can be kept in objects or by the address itself. The app shows and spends both. Without objects, a transfer names its network, so that it cannot be repeated on another one.
- Exchanges on TON recognise a deposit by its memo. The memo field is always visible, a memo in a scanned code is kept, and the app warns when the recipient is known to need one.
- Addresses with a wrong checksum, a wrong length, or the zero address **must** be refused.
- A signed transfer goes to all servers of the network. It counts as refused only when every one of them refuses, because a server that failed may still have passed it on. A transfer that no server knows after an hour is given up on EVM networks. Sending it again uses the same number, so only one of the two can ever be carried out.
- Amounts are integers in base units. Input with too many decimals is refused, never rounded.
- The account key drawing helps people recognise an account. It carries very little information and **must not** be presented as proof that two addresses are equal.

## Connecting to apps

Both apps can connect to websites that use [Jabat](https://github.com/ikhsan0x/jabat). The website shows a link or a QR code, which the Android app scans, and the two then talk through a relay that the website chose, encrypted from end to end. Such a website is a stranger, and everything that it says is a claim. The Android app also has [a browser](#the-browser-in-the-android-app), whose pages ask in another way. The rules here hold for both.

- An app gets only the address of the account that was open when the user agreed, on EVM networks that are switched on. It never gets a key, a list of accounts, or anything about other networks.
- Nothing is signed without a press of a button for that very request. A request covers the screen, and its button works only a moment later, because the user may have been about to press something else.
- Four kinds of requests can be approved: signing a text, a plain transfer, a call of a contract, and structured data. Everything else **must** be refused, such as hashes without an explanation (`eth_sign`), transactions that are signed but not sent (`eth_signTransaction`), new contracts, calls of the user's own address, several calls at once (`wallet_sendCalls`), and handing the account over to a contract (EIP-7702).
- For a transfer, the app takes over only the recipient, the coin and the amount. The fee and the number of the transaction are worked out as for any other transfer, and the same confirmation screen shows the result. A token that has the name of a built-in one but another contract **must** be refused. Names are compared by how they look, so letters of another alphabet or digits in front do not help. `look-alikes.json` in `shared/test-vectors/` has examples for both apps.
- The fee and the number of a call are worked out by the app as well. The bytes **must** match `calls.json` in `shared/test-vectors/`.
- A text **must** be signed only with the prefix of EIP-191, which the part that holds the keys adds itself. No transaction can begin with it. The signatures **must** match `messages.json` in `shared/test-vectors/`.
- The confirmation screen shows the whole text, and characters that are invisible or turn the text around by their number. A message that is not a text needs a second yes, because it can stand for anything, such as a transfer from an account that several people share.
- A text that logs in to a website (ERC-4361) **must** name the same host as the app that asks for it. Otherwise an impostor could pass the login of another website on to the user.
- Structured data (EIP-712) is read strictly and brought into one form, with only the parts that count for the signature. The screen shows that form, and the part that holds the keys refuses any other, works out the hash itself, and **must** match `typed-data.json`. Data for another network is refused.
- The name and address of an app are its own words. The app says so, and asks the user to compare the address with the one in the browser. Only in the browser of the Android app is the address known.
- The keys of a connection are stored encrypted with the rest of the wallet's data, and a connection ends after seven days. While the wallet is locked no connection is open, and requests wait at the relay for a few minutes.
- An app can have one request on the screen, and all apps together five. Each request has a button that ends the connection.
- On Android, every signature needs the fingerprint or the screen lock, a login while connecting included. The request is drawn by the app itself in its own window, over everything else, so neither a page nor another app can cover it.

### Calls of contracts

Most wallets are emptied by a call or a signature that the owner approved. A call does not say what it does, so the app tries it out before it asks the user.

- The servers of the network carry the call out without recording it (`eth_simulateV1`). The app reads the balances and permissions before and after it, in the same trial. The screen shows the difference, never what the website or the contract says about itself.
- A call that cannot be tried out **must** be refused. This is so on Avalanche, whose servers do not offer it.
- Every server that can do it is asked, and each tries twice: once for free, and once with the real fee, because a contract can notice a free trial and behave only then. Only on Monad there is no trial with the fee. The screen shows the result that costs the user the most. When the trials do not agree on what comes, what goes or who gets permission, the call is refused.
- A contract **must not** be able to tell a trial from the real thing. The block of a trial therefore has the random number of a real one, which servers otherwise leave at zero. Balances are read in a way that cannot leave a trace, from an address that is new each time. And what the logs name **must** be the same with and without those reads. `web/tests/live.test.ts` checks this on the real networks.
- Coins that go along with a call are always shown as leaving. What came back in the trial is another line, because it may stay away the next time.
- A call that fails in a trial, that moves something the app cannot read, or that does more than sixty things **must** be refused.
- A trial is good for a minute. After that, it is repeated and shown again before anything is signed.
- Permission to take a token starts at the balance or at what the website asks for, whichever is less, and the user can change it. An amount without a limit is never the default.
- Whoever gets permission **must** be a contract, on every server that answers. An account that only points to a contract (EIP-7702) does not count. Thieves usually collect with an ordinary address.
- A request for permission that no trial can show **must** be refused, so that it never looks like the end of one.
- Some things need a second yes, in a box that starts empty: a call that changed nothing which can be measured, because it can still give away a deposit or a loan elsewhere, permission for a whole collection of NFTs, permission without a limit or for more than the balance, a token that comes in with a name that looks like an official one but another contract, and structured data that the app does not understand.
- Permissions in structured data (EIP-2612, the form of DAI, and Permit2) are recognised by their exact definition, and shown like any other permission. The amount in them cannot be changed.
- Permissions that were given through Kuncira are listed, with what the network says that they allow now, and can be taken back. A signature that was not used yet cannot be taken back this way, and the list says so.

### The browser in the Android app

The browser opens websites in Android's own WebView, inside the wallet's app. The page is a stranger's program, running next to the keys, so these rules keep the two apart. `Browser.kt` decides what a page may ask, and `WebPages.kt` shuts the WebView in.

What a page can do:

- A page **must** have only one way to the wallet: sending text messages, which the app reads as strictly as those of any other app. No object of the app is within its reach (`addJavascriptInterface` **must not** be used), and nothing in the injected script `provider.js` is a guard, because the page can change it.
- Who is asking **must** come from the browser, never from the page: each message carries the origin that WebView itself knows. Only the page in the main frame counts. A frame inside it, such as an advertisement, is not heard, and neither is a page without encryption.
- Before the user connects a page, it learns no address, and not even that there is an account. A connection belongs to one origin and one account, and ends after seven days, when the user disconnects it, or when the browsing data is cleared. `a.example` and `b.a.example` are two websites, but pages that share one origin, as on some hosts of many websites, share the connection too.
- Only the page on the screen can ask. A request ends with the page that made it, and when the wallet locks. After three refusals in a row, the page is not heard until it is loaded again.
- A connected page can read from the servers of a network through the app, from a list of questions that change nothing. It cannot pass on a transaction that is signed already, or add a network or a server. Choosing among the networks that are switched on needs no yes, because it moves nothing and every request names its network.

What a page cannot reach:

- Files, content of other apps, the camera, the microphone and the location are refused without asking, and so are downloads and choosing a file. The camera of the wallet is only for codes.
- Everything **must** be encrypted, also what a page loads from a server on this phone. A certificate that is wrong is never accepted.
- Links to other apps are blocked, because they could open an app that looks like this wallet. The exception is a link of Jabat that the user has touched, which leads to the page that shows what the app wants.
- Windows of a page (`alert` and the like), second windows and the full screen are off, because they could look like the wallet or hide the address. The page is cut off at the bar above it, which shows the host from its end, because the end says who owns it.
- While a request is on the screen, the page is invisible, gets no touches and cannot take the keyboard.
- Google's Safe Browsing stays on, cookies of other websites are off, and WebView must be new enough for these rules. An older one shows a notice instead of pages.

What the start page lists follows [its own rules](dapps.md). A search does not leave the phone: the field takes the name of a listed app or a whole address, and there is no search engine behind it.

## Threats and answers

| Threat | Answer | What remains |
|---|---|---|
| Stolen phone or laptop | Encrypted seed, auto-lock | A weak web password can be guessed offline. Argon2id slows this down but does not stop it |
| The official website is hacked and serves altered code | No third-party scripts, a strict content security policy with Trusted Types, self-hosted builds with published checksums | A hacked host can still serve malicious code to visitors. Self-hosting or the Android app avoids this |
| Somebody takes over the user's Google or Apple account | Those accounts give passkeys to a new device only after its owner's screen lock or PIN was entered as well. The app says this before it makes the wallet | Whoever has the account and knows the screen lock or PIN can take the coins. Wallets that were made with 12 words are not affected |
| The passkey is deleted, or the account is closed | The reminder to write down the 12 words, and the warning when the wallet is erased | Without the passkey and without the words, the coins are lost |
| A compromised dependency | Few dependencies, exact versions, lockfiles with checksums, install scripts disabled | A malicious release adopted before anyone notices. We use recent versions, so updates need a careful look |
| A fake app or website | One official source, listed in the README | People can still be tricked. Kuncira never asks for a seed phrase outside the import screen |
| A malicious or broken RPC server | Fallback servers, a check that the server is on the right network (the chain ID, or the first block on TRON, Solana, Bitcoin, Litecoin, Dogecoin, Sui and TON, or the network's number on the XRP Ledger), an answer with an error status is never read as an empty account, and signing that never depends on server data being honest about the recipient or amount. A warning when the fee is high compared to the amount | A server can lie about balances and fees, and it sees the user's address and IP address. For Bitcoin and Litecoin it can also invent payments, so that the wallet moves on to addresses that other wallets do not look at |
| Address poisoning, where look-alike addresses appear in the history | Full address on confirmation, a warning for first-time recipients | The user still has to compare |
| Tiny incoming transfers that advertise scams or look-alike addresses | Hidden from the history on TRON, Solana, Bitcoin, Litecoin, Dogecoin, the XRP Ledger, Sui and TON when they are below 0.01 TRX, 0.0001 SOL, 1,000 satoshi, 3,000 litoshi, 0.1 DOGE, 0.01 XRP, 0.01 SUI, 0.01 TON or 0.01 of a built-in token, and counted below the list. The text of an incoming transfer is never shown. Such small coins of Bitcoin, Litecoin and Dogecoin are never spent, because that would link addresses | They still arrive in the balance |
| Solana tokens that take a part of every transfer, or let their maker block it | They cannot be added | A maker can still freeze many ordinary tokens, also USDC and USDT |
| Fake tokens | Built-in tokens checked against the issuer's list, contract address shown for the rest | Anyone can create a token with any name |
| A dishonest website that is connected | A text and structured data are shown in full, and a transfer and a call with what they move. A login to another website is refused, and so is permission for the address of a person | People can still be talked into something. A contract can change between the trial and the block that carries the call out, and some rights leave no trace that the app looks for, such as those inside a lending or name service |
| A website that imitates another one, in the browser of the Android app | The list on the start page has addresses that were checked with the projects. Before it connects, the app shows the real host and says whether it is in the list. A login to another website is refused | People can still type or follow a wrong address and approve what a fake website asks for |
| A listed website is hacked, or its domain is taken over | The same as for a dishonest website: nothing happens without a request that shows its effect | The list says who a website belongs to, not that it is safe today |
| A page breaks out of WebView through a flaw in it | WebView is updated by the Play Store like a browser, and runs pages in a process of their own without rights. The seed phrase is not in memory between uses, and the key in Keystore needs the user every time | A flaw that also takes over the app could change what the next request shows. Large amounts belong on a hardware wallet |
| A server that lies about a trial | Two servers are asked where there are two, and they have to agree | HyperEVM and Monad have only one server that can try a call out, and an own server is asked alone. It could then hide what a call does |
| Another app on the phone draws over the wallet or passes on touches | Such windows are hidden on Android 12 and newer, and touches through them are ignored | Apps with accessibility rights can still read the screen |
| Malware on an unlocked device | None | Software wallets cannot defend against this. Large amounts belong on a hardware wallet |

## Privacy

- No analytics, no crash reporting service, no account.
- Balance requests go to the servers of each network that is switched on, or only to the server chosen in settings.
- Opening a transfer in the Android app asks the same servers about that one transaction, to show its nonce, fees and confirmations. Nobody else is asked.
- Prices of coins outside the EVM networks are read from Chainlink on an EVM network. Such a request never contains an address.
- TRON's history comes from TronGrid, which is also one of TRON's balance servers. With an own server for TRON, only that server is asked.
- Solana's history comes from its balance servers, and each transaction is asked for one by one. Free servers keep only the last days, so the app stores what it has seen, encrypted with the rest of the wallet's data.
- Bitcoin and Litecoin accounts have many addresses. The app shows a new one after each use, and sends change to a separate branch, as BIP-84 describes. This hides the account from other people, but not from the balance server, which is asked about all of the addresses together. An own server avoids this.
- A Dogecoin account is one address that never changes, as in most wallets for this coin, because its free servers allow too few questions for more. Everyone who knows the address can see the whole account. SoChain or BlockCypher shows the account, and dRPC or BlockCypher passes transactions on. The app stores the history that it has seen, encrypted with the rest of the wallet's data, so that it asks less.
- The extended public key of a Bitcoin or Litecoin account would show all of its addresses. It **must not** be sent to a server or shown in the app.
- TON's free servers allow about one question per second, so the app shares its questions between two of them, and both see the account. For a transfer without a memo, TonAPI is asked whether the recipient needs one. With an own server, only that server is asked.
- Balances, history and transfers on Sui go through the free GraphQL servers of the Sui Foundation and Triton. Both are meant for development, limit how much each user may ask, and promise nothing about their uptime. An own server can replace them.
- A connected app sees the address that was shared, and with it the balance and history on every EVM network. The relay that the app chose sees the user's IP address and when messages pass, but not what they say. Nothing connects to a relay before the user opens the link of an app. A call that an app asks for is sent to the servers of its network to be tried out, also when the user declines it afterwards.
- In the browser of the Android app, every website sees the user's IP address and which phone and browser it is, like in any other browser. WebView also names the app to every website, in the header `X-Requested-With`, and offers no way to turn that off, so a website can know that a visitor has Kuncira, but not an address. Cookies and data of websites stay on the phone, outside the encrypted data of the wallet, until the user clears them or erases the wallet. The app keeps the icons of listed websites that were opened, and no history.
- Safe Browsing in WebView can ask Google about an address that looks dangerous. WebView's statistics about how the app uses it are switched off. Reports of crashes follow the setting of the phone.
- Full history of the EVM networks uses Etherscan. It is off by default and needs the user's own API key, because a key inside an open-source app is public. Etherscan's free plan covers Ethereum, Arbitrum, Polygon, Plasma and Monad, not Base, Optimism, BNB Chain, Avalanche or HyperEVM.

## Not covered in the first version

Hardware wallets, connecting to apps outside the EVM networks, links that open the Android app from another browser, calls of contracts on Avalanche, several calls at once, a list of known thieves, multisig, staking for cheaper TRON transfers, raising the fee of a Bitcoin transfer that waits, Bitcoin and Litecoin accounts of older wallets whose addresses begin with `1`, `3`, `L` or `M`, Litecoin's private side (MWEB), except for receiving from it, Dogecoin on further addresses of wallets that use a new one each time, tokens on the XRP Ledger, closing an account there to free the XRP that it keeps, seed phrases of TON wallets such as Tonkeeper, which use the same words in another way, TON wallets of the newer contract version 5, and recovery without the seed phrase or a passkey.

Kuncira has not been audited. Releases stay labelled as beta until an independent audit is done.
