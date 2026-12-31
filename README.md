<div align="center">

# Haveno Android App

**Trade Monero directly with other people, from your phone.**

A native Android app for [Haveno](https://github.com/haveno-dex/haveno), the decentralized Monero exchange.
No company in the middle, no account to register. Everything runs over Tor.

**[Website](https://monerobull.github.io/Haveno-Android-App/)** · **[中文网站](https://monerobull.github.io/Haveno-Android-App/zh/)** · **[Download](https://github.com/monerobull/Haveno-Android-App/releases/latest)**

![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff)
![Haveno 1.15.0](https://img.shields.io/badge/Haveno-1.15.0-ff6600)
![AGPL-3.0](https://img.shields.io/badge/License-AGPL--3.0-blue)

<img src="docs/screenshots/offers.png" width="24%" alt="Offer book"> <img src="docs/screenshots/take-offer.png" width="24%" alt="Taking an offer"> <img src="docs/screenshots/trade.png" width="24%" alt="A running trade"> <img src="docs/screenshots/chat.png" width="24%" alt="Chat with the other trader">

<img src="docs/screenshots/create-offer.png" width="24%" alt="Creating an offer"> <img src="docs/screenshots/networks.png" width="24%" alt="Picking a Haveno network"> <img src="docs/screenshots/market.png" width="24%" alt="Market prices"> <img src="docs/screenshots/wallet.png" width="24%" alt="Wallet">

</div>

> [!WARNING]
> **This is an early version.** The important work, like your wallet and your trades, is done by
> Haveno's own software, which the app only controls. Start with small amounts and make a backup.

## Get the app

Download the `.apk` from the [latest release](https://github.com/monerobull/Haveno-Android-App/releases/latest) and open it on your phone. The current version is made for
Haveno 1.15.0. Releases are built from this code by [GitHub Actions](.github/workflows/build.yml).

## Pick your network

On the first start you pick a Haveno network: **RetoSwap (Mainnet)**, **Haveno (Testnet)**, or your own by the link to its daemon. The app opens that one from
then on. You can switch under *More → Network*: every network has its own Monero wallet, trades, accounts and backups, and only one runs at a time.

**This app is not affiliated with any Haveno network.**

## Updates of Haveno

Networks release new versions of Haveno more often than this app changes. Under *More → Haveno version* the app offers them once they are known to work with it, and
installs them when you say so. Daemons of RetoSwap are only accepted with RetoSwap's signature. There is no way back to an older version, so make a backup first.

The app also tells you when there is a new version of itself, with a link to the download. It looks once a day, which you can switch off. If it is connected to your desktop
client or your own node, it asks through the same Tor connection that leads there.

## Ways to use it

- **Everything on your phone.** The app downloads Haveno, Tor and what they need (396 MB, once; 1.6 GB of storage) and runs them itself.
- **Your desktop client.** Use the account you have in Haveno on your computer, over Tor. Easy on battery and storage, but the computer has to stay on. In Haveno, go to *Account → Mobile*, choose *Enable mobile access* and scan the code with the app. This needs a version of Haveno that has
  this page ([haveno#3020](https://github.com/haveno-dex/haveno/pull/3020), not released yet). The seed words, backups, the account password and the Monero nodes stay with the desktop client.
- **Your own node**, under *Advanced*. Connect to a Haveno daemon at home or on a server, also over Tor. If it shows a QR code, like
  [Haveno-remote-node](https://github.com/atsamd21/Haveno-remote-node), you can scan it. Here the app also does backups, the account password and the
  Monero nodes.

For the last two, the app has its own small Tor, so there is nothing else to install. While the app is closed, it connects about every 15 minutes to look for news. During
an open trade, and while an instant crypto offer of yours is online, it stays connected and shows a quiet notification. *More → Connection → Always stay connected* does that all the time. If you prefer [Orbot](https://orbot.app), or
your internet provider blocks Tor, choose Orbot when you connect.

You need Android 10 or newer on a 64-bit phone.

## Languages

The app speaks English and Simplified Chinese. Pick one on the first page or under *More → Language*. The translations are in
[`core/src/main/resources/haveno/lang`](core/src/main/resources/haveno/lang), in a format that programs like [Poedit](https://poedit.net) open. Corrections are welcome.

## What is new

This app is a complete rewrite of [atsamd21/Haveno-app](https://github.com/atsamd21/Haveno-app). It adds and fixes the following.

### New features

**Trading**
- Every trade says what to do next, with its steps and deadline
- Ask to cancel a trade, and accept or decline when the other side asks
- Send pictures and files in chats
- Attach the trade chat to a dispute, because the arbitrator does not get it otherwise
- Any offer can be private, with or without a buyer deposit
- Show only the offers that need no deposit
- The passphrase of a private offer is shown right after publishing, with a copy button
- Copy an offer, for example for a second payment method backed by the same funds
- One-tap price steps: more for you, or taken faster
- Accounts for instant crypto trades, which finish within an hour
- An offer sets aside only the XMR it needs, so the rest stays free
- Confirm that the payment was sent or received also while a dispute is open
- If an amount is too high, the app names the limit that Haveno really applies
- An offer made while XMR is still locked says what it waits for and how long that takes

**Wallet and market**
- Scan a QR code to send Monero; an amount in the code is filled in too
- Copy button for the seed words, which clears the clipboard afterwards
- Price chart with the daily median, so single odd trades do not distort it

**Safety and information**
- In English and Simplified Chinese (简体中文), switchable at any time
- App lock with fingerprint or screen lock
- The app shows your account password before the first backup, because a backup cannot be restored without it, and warns you if the phone can no longer read it
- Screenshots are blocked on sensitive pages
- Notifications say what happened in a trade and open the right page
- Messages from the network arrive as notifications
- A trading halt is explained in plain words instead of a technical error
- Pair the phone with Haveno's desktop client, or with your own node, by scanning its QR code
- Tells you when a new version of the app is out
- Warns you if your computer or your own node runs a version of Haveno that is not known to work with the app

### Fixes

- **Trades do not get lost.** Every trade the app has seen is stored on the phone, encrypted, and stays visible while the node is off
- Failed trades are listed
- A trade or chat on screen is only updated by its own trade, so a payment cannot be confirmed on the wrong one
- One failing request no longer empties the whole trades page
- If an answer gets lost, the app says "result unknown" instead of hiding the error
- The node is shut down cleanly, so it can save its data
- Works with Haveno 1.15.0, which needs a value for taking offers that older clients do not send
- Every installation has its own random account password
- Downloads are only used if their checksum matches
- Android's cloud backup is switched off for the app's data

### For network operators

- People can add your network by the link to its daemon, or you ship it on the list
- One command puts your network on the list. It reads the trading fees, version and data folder from your own daemon
- It refuses settings that would hide users' wallets or mix up test and real networks
- Signed releases of your own app

See **[OPERATORS.md](OPERATORS.md)**.

### Not there yet

- Languages other than English and Simplified Chinese
- No 32-bit phones

## Build it

You need JDK 21 and the Android SDK.

```
git clone https://github.com/monerobull/Haveno-Android-App
cd Haveno-Android-App
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

The app is then in `app/build/outputs/apk/debug`.

### Publish a release

1. Raise `versionName` in `app/build.gradle.kts` and `app.build` in `app.properties`, and describe the release in `docs/releases/VERSION.md`.
2. Push that to `main`, then the tag: `git tag v0.2.4 && git push origin v0.2.4`.

GitHub then tests, builds, signs and publishes the app. The key is in the environment `release` of the repository, as the secrets `RELEASE_KEYSTORE` (in base64) and
`RELEASE_KEY_PASSWORD`, with the fingerprint of its certificate in the variable `RELEASE_CERTIFICATE`.

| Folder | What is in it |
|---|---|
| `app` | The Android app: pages, notifications, and running Haveno and Tor on the phone |
| `core` | Everything that decides what you see about your money, free of Android and covered by tests |
| `proto` | Haveno's interface, copied unchanged from the daemon |
| `networks` | The networks on the list; which of them the app has is in `app.properties` |
| `tools/network.py` | Setup for network operators |
| `approved-versions.txt` | The Haveno versions that work with the app; every installed app reads it before it offers an update, and to know whether the Haveno on your computer or your own node fits |

## Thanks and licenses

This app is under the [GNU AGPL v3](LICENSE), like Haveno itself. It is not endorsed by the Haveno developers.

- [Haveno](https://github.com/haveno-dex/haveno), the exchange this app is for (AGPL-3.0)
- [atsamd21](https://github.com/atsamd21) for the [original app](https://github.com/atsamd21/Haveno-app), and for the builds of the
  [daemon](https://github.com/atsamd21/haveno), its [Linux environment](https://github.com/atsamd21/rootfs) and
  [proot](https://github.com/atsamd21/proot) (GPL-2.0) this app uses
- [Tor](https://www.torproject.org) (BSD), built for Android by the [Guardian Project](https://github.com/guardianproject/tor-android)
- [Ionicons](https://ionic.io/ionicons) for the icons (MIT)

## Support development

If this app is useful to you, you can support its development with Monero:

```
83wX6s6CfpwSBAWy7XGZsBamxuhECDmfretTdTjaYkgW7csz89gKpi7c1qQ7nFXLDked45Zc5UrwMLz8css8JnRFCegfTNy
```
