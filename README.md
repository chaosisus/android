# chaos is...us for Android

Browse bands and records from [chaos is...us](https://chaosis.us), stream a release, or bookmark it for offline listening. The app comes with a catalogue and checks for updates when you open it.

[Download the latest signed APK](https://github.com/chaosisus/android/releases/latest) or [add the app to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/chaosisus/android). In Obtainium you can also paste `https://github.com/chaosisus/android` into Add app.

New releases uses catalogue release dates and falls back to the year when the day is unknown. Essentials shows the earliest playable LP from each of the top 100 ranked bands with an eligible LP.

If you’re switching from a debug build to a signed release, export your bookmarks from Saved before uninstalling the old app. Import them from Saved after installing the release. You’ll need to download offline audio again.

## Build a local APK

Use JDK 17, Android SDK 35 and Hugo 0.164.0. Set `ANDROID_HOME` to your SDK directory and put `hugo` on your `PATH`.

Run these commands from the Android repository. If you already have the site checked out alongside it, skip the clone.

```sh
git clone https://github.com/chaosisus/site.git ../site
./gradlew assembleDebug
```

Gradle runs Hugo against `../site` to generate the catalogue and bundles the site’s About page and font licenses. It downloads the pinned yt-dlp release and checks its SHA-256 digest. To rebuild with the same catalogue, use the same site commit.

The build produces an ARM64 APK for Android 8 or later at `build/outputs/apk/debug/chaos-is-us-debug.apk`.

GitHub Actions runs the JVM tests and builds an unsigned release APK against the latest site commit. The build log records the site commit.

## Release signing

`./gradlew assembleRelease` builds an unsigned APK. To sign locally, run `./gradlew assembleRelease -PsignRelease`. Gradle reads the PKCS#12 keystore `release.p12` (alias `chaos`) and its single-line `password` file from `~/.config/chaosis/android-release/`. Keep both files private and back them up securely. Updates require the same signing key.

For each stable release, increment both Android version fields and add a Fastlane changelog named after the version code. Use a matching `v<versionName>` tag. Attach the signed release APK as `chaos-is-us.apk` to the GitHub release. The website reads the latest release and links to its single APK. Obtainium tracks the repository. Check the signing certificate against the previous release before publishing.

## Tests

Run the catalogue and search tests on the JVM with JDK 17.

```sh
./gradlew testReleaseUnitTest
```

With an Android device or emulator connected, run the playback, UI, download and storage tests.

```sh
./gradlew connectedQaAndroidTest
```

The QA build uses a separate application ID and disables automatic catalogue refresh. The tests reset QA preferences and use local HTTP responses and generated WAV tracks. They exercise Media3 playback and simulated failures. Live provider availability and YouTube extraction require separate checks.

## License

The Android app source code is licensed under the GNU General Public License version 3 only (GPL-3.0-only). See [LICENSE](LICENSE). Third-party libraries, fonts and catalogue content retain their own licenses.
