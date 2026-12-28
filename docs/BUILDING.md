# Building Armanx / ساخت آرمانکس

## Layout

- The Gradle project lives in **`app/`** (not the repository root): run every `./gradlew` command from `app/`.
- `app/settings.gradle` still names the root project **`Ayar`** (the app's old name). Do not rename it, and keep the
  package / applicationId **`com.ayar.agent`**: changing either breaks updates over the installed app.
- The output APK is `app/build/outputs/apk/release/Armanx-release.apk`.

## Requirements

- **JDK 17** (e.g. Eclipse Temurin 17; AGP 8.13 needs at least 17). Set `JAVA_HOME` to it.
- **Android SDK** with **platform 36** (`platforms;android-36`) and **build-tools 35.0.0** (minimum for AGP 8.13; since 3.7, before that 34.0.0).
  Set `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) to the SDK folder, or write it in `app/local.properties`:
  ```properties
  sdk.dir=/path/to/Android/Sdk
  ```
  `local.properties` is machine-specific and ignored by git.
- Internet access for the first build (Gradle **8.13** via the wrapper, **AGP 8.13.2**, **Kotlin 2.1.21** (K2), AndroidX from Google/Maven Central).
  Since 3.7; up to 3.6 it was Gradle 8.7 / AGP 8.5.2 / Kotlin 1.9.24 with `android.suppressUnsupportedCompileSdk`, which is no longer needed.
- About 6–8 GB RAM. Run the unit tests and `assembleRelease` as two separate Gradle runs.
- On an arm64 Linux host, Google's `aapt2` is x86_64-only; either use an x86_64 machine or point
  `android.aapt2FromMavenOverride` (in `~/.gradle/gradle.properties` or `-P…` on the command line) at an `aapt2` that runs on
  your host. It should match the AGP version: for AGP 8.13.2 that is `com.android.tools.build:aapt2:8.13.2-14304508:linux`
  (x86_64, e.g. run through `qemu-x86_64`).

```sh
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=$HOME/Android/Sdk
sdkmanager "platforms;android-36" "build-tools;35.0.0"
```

## Signing

Release signing reads `app/keystore.properties`, which is **never committed**:

```properties
storeFile=my-release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

- **Official builds** use the original key (`ayar-release.jks`, cert SHA-256 `3d24a406b4909943…`), which lives only in
  the owner's offline backup (`signing/`). Copy both files into `app/` before building. Only APKs signed with this key
  can update an installed Armanx.
- **Your own key** (for a fork or testing):
  ```sh
  cd app
  keytool -genkeypair -v -keystore my-release.jks -alias mykey -keyalg RSA -keysize 4096 -validity 10000
  # then create keystore.properties as above with storeFile=my-release.jks
  ```
  An APK signed with another key installs only after uninstalling the official Armanx (its data is lost).
- **No `keystore.properties`**: `assembleRelease` prints a warning and signs with the **debug key**;
  `assembleRelease -PunsignedRelease` leaves the APK unsigned.

## Build

```sh
cd app
./gradlew testReleaseUnitTest     # unit tests (Robolectric); 4.7: 1115 tests (1112 pass, 0 failed, 3 skipped) including 161 Robolectric screen tests (add -Pscreens for screen renders)
./gradlew assembleRelease         # separate run → build/outputs/apk/release/Armanx-release.apk
```

Check the result (build-tools 35.0.0):

```sh
apksigner verify --print-certs build/outputs/apk/release/Armanx-release.apk | grep SHA-256
aapt2 dump badging build/outputs/apk/release/Armanx-release.apk | head -1   # versionCode='29' versionName='3.7'
```

## Optional helper scripts

- `scripts/fetch_runtime.sh` — re-downloads proot/talloc/libandroid-shmem (pinned SHA-256) into `app/src/main/jniLibs/`.
- `scripts/strings_v3*.py`, `scripts/gen_scripts_kt.py` — regenerate strings and `GeneratedScripts.kt` (idempotent; already applied).
- Machine-specific build/backup scripts are not in the repository; they live in the owner's offline backup.

## ABIs

The built-in Linux (proot) and the offline model need **arm64-v8a** (x86_64 is included for emulators).
On **armeabi-v7a** phones the app installs, but the built-in Linux and the offline model do not work.
