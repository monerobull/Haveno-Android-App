# Your Haveno network in this app

People can add your network themselves: **Pick a Haveno network → Add a custom network**, with the link to your release. That works if the release has
`daemon-linux-aarch64.jar` (and `daemon-linux-x86_64.jar` for the few phones that need it) and the version in `runtime.properties`. The app reads the
trading fees, the data folder and whether it is a test network (no real seed nodes for the main network) out of your daemon.

To have it on the list from the start, or to ship an app of your own, build it. You need Python 3, a JDK (21) and the Android SDK.

## Put a network on the list

    python3 tools/network.py set yournetwork https://github.com/YOU/haveno/releases/tag/v1.15.0 --name "Your Haveno"

- This writes `networks/yournetwork.properties` with the fees, the version, the data folder and the checksums of the downloads, and adds the network to
  `app.networks` in `app.properties`. There is nothing to edit by hand. Look at what it prints: the fees must be yours.
- `yournetwork` names the folder of the wallet on every phone. Choose it once and never change it.
- If the release is on your own web server, give the address of the folder that has the two files.
- For a test network add `--stagenet`.
- Logo: put a drawable into `app/src/main/res/drawable` and add a line to `logo` in `Networks.kt`. Without one the first letter is shown.

To give new users a newer daemon from the start, run the command again with the new address, without `--name`. The build number goes up so that phones accept the
update; those that already have the same or a newer daemon keep it. If the daemon has a version this app was not made for, the command stops: update the app's code first.

`python3 tools/network.py show` tells what the app offers.

## Updates of your daemon

People get a new daemon inside the app, without a new version of the app. Once a day the app looks at the latest releases of your project on GitHub, and offers the
newest one if

- its number is higher than that of the installed one: name the release like `v1.16.1-yournetwork`,
- it has `daemon-linux-aarch64.jar` (and `daemon-linux-x86_64.jar`),
- it is not marked as a draft or pre-release,
- its Haveno version is approved in [approved-versions.txt](approved-versions.txt) of this project. `1.16` there covers every 1.16.x, so your own small fixes need
  no approval. It is about whether the app works with that version, not about your daemon.

**Sign your releases.** Put your public key into `networks/yournetwork.asc`. From then on the app only accepts daemons you signed, even if somebody takes over your
GitHub account. A release needs two more files:

- one ending in `.hashes`, with the name of each file and below it `sha256:` and its checksum:

      daemon-linux-aarch64.jar
      sha256:2f50fecb3149e369d448e711778e154785ea3ec964d0340d04a92bf8c67bde05

- its signature with the same name and `.sig`: `gpg --detach-sign 1.16.0.hashes`

Sign with the main key, not a subkey, as gpg does unless you made one for signing. The app ignores when the key expires. With a new key, the app needs an update
before people can get your releases.

If your daemon is on another web server, the app looks whether the file behind the link has a newer version. Signatures work only with GitHub.

## Ship your own app

1. In `app.properties` set `app.id`, `app.name` and `app.link`, and leave only the networks you want in `app.networks`. The id identifies the app on a phone.
   Choose it once; with another one it is a different app with empty wallets.
2. `python3 tools/network.py key` makes the key that signs your app. **Back up `release.keystore` and `signing.properties` and keep them secret.**
   Without them you cannot update the app for the people who have it. Git ignores both files.
3. `./gradlew :app:assembleRelease` builds `app/build/outputs/apk/release/app-release.apk`, signed and ready to publish.

Once a day the app looks for a new version of itself at `app.link` + `/releases/latest` and tells people about it. That works if `app.link` is a project on GitHub
whose latest release has the version in its tag, like `v0.3.0`, and it is compared with `versionName` in `app/build.gradle.kts`. With another link the app never says
anything about new versions.

If only the app changed and not a daemon, raise `app.build` by one yourself. `-Papp.file=other.properties` builds a second app from the same code; that file
only needs the lines that differ from `app.properties`.

If you shipped this app when it was for one network only, set `app.firstNetwork` to the id of that network. The app then finds the wallets people already have.

Your own icon: replace `launcher_foreground.xml` and `launcher_monochrome.xml` in `app/src/main/res/drawable`, and `launcher_background` in
`app/src/main/res/values/colors.xml`.
