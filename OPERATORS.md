# Shipping this app for your Haveno network

You need Python 3, a JDK (21), the Android SDK, and a Haveno release of your network that contains `daemon-linux-x86_64.jar` and
`daemon-linux-aarch64.jar`. The app is made for the daemon version in `runtime.properties`.

## Once

    python3 tools/network.py set https://github.com/YOU/haveno/releases/tag/v1.15.0 --name "Your Haveno" --id org.example.haveno
    python3 tools/network.py key
    ./gradlew :app:assembleRelease

The app is then in `app/build/outputs/apk/release/app-release.apk`, signed and ready to publish.

- The first command reads the trading fees, the version and the data folder out of your daemon and writes them to `network.properties`,
  together with the checksums of the downloads. There is nothing to edit by hand. Look at what it prints: the fees must be yours.
- `--id` identifies the app on a phone. Choose it once; with another one it is a different app with an empty wallet.
- The second command makes the key that signs your app. **Back up `release.keystore` and `signing.properties` and keep them secret.**
  Without them you cannot update the app for the people who have it. Git ignores both files.
- If the release is on your own web server, give the address of the folder that has the two files.
- For a test network add `--stagenet`.

Your own icon: replace `launcher_foreground.xml` and `launcher_monochrome.xml` in `app/src/main/res/drawable`, and `launcher_background` in
`app/src/main/res/values/colors.xml`.

## For every new daemon release

    python3 tools/network.py set https://github.com/YOU/haveno/releases/tag/v1.15.1
    ./gradlew :app:assembleRelease

Name, id and data folder stay as they are, and the build number goes up so that phones accept the update. Phones load the new daemon after the
app update. If the daemon has a version this app was not made for, the command stops: update the app's code first.

If only the app changed and not the daemon, raise `app.build` in `network.properties` by one yourself.

## Several networks

    python3 tools/network.py set … --file test.properties
    ./gradlew :app:assembleRelease -Pnetwork.file=test.properties

`python3 tools/network.py show` tells what the app is set up for.
