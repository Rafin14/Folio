# Build Folio

## Requirements

- JDK **21**; Android bytecode targets Java 17.
- Android SDK platform **37**, build-tools **36.0.0**, and platform-tools.
- NDK **27.2.12479018** and CMake **3.22.1**.
- Internet access for the first dependency download.
- Android **8.0 / API 26+** to run the app.

The Gradle wrapper selects Gradle **9.6.0**. The project uses Android Gradle Plugin **9.4.1** and a single `:app` module.

Open the directory containing `settings.gradle.kts` in Android Studio. Install the required SDK components through SDK Manager. Set `JAVA_HOME` to JDK 21 and `ANDROID_HOME` to the Android SDK, or let Android Studio configure the SDK path.

Folio bundles the scanner and Full Page OCR models. The [layout model](docs/MODELS.md) is optional. Building requires no model download. Before running device tests that perform layout analysis, download the model on your test device under **Settings → Text recognition**.

## Build an APK

From the project root on Windows:

```powershell
.\gradlew.bat :app:assembleDebug
```

On Linux or macOS:

```sh
chmod +x gradlew
./gradlew :app:assembleDebug
```

APKs are written to `app/build/outputs/apk/debug/`. Choose the APK matching the device architecture: `arm64-v8a`, `armeabi-v7a`, `x86`, or `x86_64`.

For a universal APK with all four architectures, use the distribution option on Windows. This compresses native libraries, disables debugging and uses your local debug signing key. Android extracts the libraries for your device during installation. Play builds use the default native packaging. A local build will have a different signing identity from the published APK.

```powershell
.\gradlew.bat :app:assembleDebug '-Pfolio.localDelivery=true'
```

For a smaller ARM-only APK on Windows, run the following command.

```powershell
.\gradlew.bat :app:assembleDebug '-Pfolio.releaseArmOnly=true'
```

The universal APK is `app/build/outputs/apk/debug/app-universal-debug.apk`. Debug APKs use Android debug signing.

Open the APK on the Android device to install it. Android may ask permission to install apps from the browser or file manager.

Google Drive Backup requires a configured Google OAuth client. Building without one leaves sign-in unavailable; the offline tools remain usable.

## Run checks

Run `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` for the build, JVM tests and lint. With an emulator or Android device connected, run `:app:connectedDebugAndroidTest` for device tests. Run device tests on a disposable emulator or test profile because the tests modify app data.

## Android App Bundle

Run `./gradlew :app:bundleRelease` with release signing configured. Bundle builds leave ABI splitting to bundletool. For a separate test installation, add `-Pfolio.playSideBySide=true` to use `dev.folio.scanner.play`. This creates a separate library and cannot update the standard app.

## Release signing

Release builds require an existing private keystore and a Git-ignored `keystore.properties` configuration. They do not fall back to debug signing. Reuse your signing certificate for app updates and register it with Google if you enable Drive integration. See [Release signing](docs/RELEASE_SIGNING.md).

## License

Folio uses [GNU AGPL v3](LICENSE). Corresponding iText source archives are included in [third-party-sources](third-party-sources), with dependency notices in [Licenses & credits](docs/THIRD_PARTY.md).
