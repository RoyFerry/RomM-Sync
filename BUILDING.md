# Building RomM Sync

It needs JDK 17 and the Android SDK (platform 35), named in `local.properties` or `ANDROID_HOME`. Everything else comes with Gradle.

```sh
JAVA_HOME=~/.jdks/temurin-17.0.20.1 ./gradlew :app:assembleDebug
JAVA_HOME=~/.jdks/temurin-17.0.20.1 ./gradlew testDebugUnitTest
```

The debug build is signed with your machine's debug key: for yourself only.

GitHub runs the unit tests and lint on each push to `master` and each pull request (`.github/workflows/checks.yml`). It has no keys and builds no release.

## Dependencies

`gradle/verification-metadata.xml` has the checksum of every dependency, and the build stops if one doesn't match. After changing a version, write the new ones and look over the diff:

```sh
./gradlew --write-verification-metadata sha256 :app:assembleDebug :app:assembleTrial testDebugUnitTest :app:lintDebug
```

## Releasing

Releases have a key of their own. Android only updates an app with one signed by the same key, so **keep a copy somewhere safe, away from this computer**: without it, everyone has to uninstall first. Make it once, outside the repository:

```sh
keytool -genkeypair -v -keystore ~/keys/rommsync.p12 -storetype PKCS12 -alias rommsync -keyalg RSA -keysize 4096 -validity 10000
```

and name it in `keystore.properties` here, which git ignores:

```properties
storeFile=/home/you/keys/rommsync.p12
storePassword=...
keyAlias=rommsync
```

The README has the [certificate's digest](README.md#check-a-download), to check a release against.

The app finds updates by the newest release on GitHub (Settings, About). For it to be offered, a release needs:

- a tag that's the version, as in `v0.7.0`, the same as `versionName`, with a higher `versionCode` than the one before;
- exactly one `.apk` among its files, signed with the key above;
- to be published: drafts and pre-releases aren't offered, nor is anything while the repository is private.

Add `app/build/outputs/apk/release/baselineProfiles/0/app-release.dm`, from the same build as the APK, to its files too. Android 12 and later then compile the app as it updates, which makes it start about a third faster; without it they wait for a time the device is idle and charging. It's optional, and versions up to 0.7.0 don't use it. With `adb`, `adb install-multiple app-release.apk app-release.dm` does the same.

What's compiled is listed in `app/src/main/baseline-prof.txt`, a line for each class used while going through the screens. After big changes to them, record it again: install a release built with `-Prommsync.record`, use the app for a minute, run `adb shell cmd package compile -m speed-profile -f app.rommsync` and `adb shell cmd package dump-profiles app.rommsync`, and turn the file that leaves in `/data/misc/profman/` into rules with `tools/profile-rules.py`.

Its description is shown in the app as what's new. To try the updater against a stand-in for GitHub, build with `-Prommsync.updates=http://…`.

`:app:assembleRelease` refuses to run without the key. To try the shrunk app without it, use `:app:assembleTrial`, which installs beside the real one.

## Layout

`romm/` is a module of its own, without screens:

- `romm/`: the RomM client, the comparison with the device, downloads (`FolderPullDestination` puts them into `<root>/<platform folder>/`, never over anything) and uploads, and Save and State Sync.
- `jobs/`: the queues those run in, one for syncs and one for the rest.
- `roms/`: what counts as a game, its title and platform, and what an archive holds.

`app/` is the app:

- `data/`: settings (with the home and away addresses), the `App` singleton that wires the `romm` module together, and `Library`, the view the screens read.
- `ui/`: Compose screens: Home, Platforms, platform gallery, game, Saves, Transfers, Server, Settings, and sign-in.
- `work/`: the foreground service that keeps transfers, the save watcher and play tracking running, both watchers, and the scheduled sync worker.

The UI is Material 3 Expressive built on RomM's own design tokens (its glass surfaces, light and dark, purple and cover shapes); `ui/Theme.kt` holds them.
