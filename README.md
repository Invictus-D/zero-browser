# Zero Browser

<p align="left">
  <img src="logo.svg" alt="Zero Browser Logo" width="96" height="96" />
</p>

[![License: LGPLv2.1](https://img.shields.io/badge/License-LGPLv2.1-blue.svg?style=flat)](LICENSE.md)

A privacy-first Android web browser powered by [WPE WebKit](https://wpewebkit.org/) and a native Rust ad-blocking & tracker-shield engine.

> **Built with AI**: This project was created entirely with AI.
>
> Based on [Igalia/wpe-android](https://github.com/Igalia/wpe-android).

---

## Features

- **WPE WebKit Engine (`wpeview`)**: Hardware-accelerated WebKit rendering on Android (`arm64-v8a`), independent of system WebView.
- **Native Rust Ad & Tracker Blocker (`rust/adblock-ffi`)**: Built on `adblock` (`brave/adblock-rust`) via C-FFI (`libzero_adblock.so`), supporting EasyList/uBlock filter lists, cosmetic filtering, and automatic background filter updates.
- **Privacy & Site Shield**:
  - Per-site shield controls (`SiteShieldPolicy`)
  - Safe browsing policy checks (`SafeBrowsingPolicy`)
  - Privacy dashboard & script injection controls (`PrivacyDashboardDialog`, `PrivacyScriptBuilder`)
  - Encrypted local storage (`SecureStorage`)
- **Modern Android App (`apps/zero`)**: Built with Kotlin, AndroidX, WorkManager, and Material Components (Min SDK 31 / Android 12, Target SDK 35).

---

## Project Structure

```text
.
├── apps/zero/              # Zero Browser Android application (org.zero.browser)
├── wpeview/                # WPE WebKit Android library & JNI/C++ WebExtension bridge
├── rust/adblock-ffi/       # Rust FFI crate (zero_adblock) for ad/tracker blocking
├── tools/scripts/          # Bootstrap & Android NDK setup scripts
├── build_release.sh        # Automated lint, test, release APK build & signing script
└── gradle/libs.versions.toml
```

---

## Prerequisites

- **OS**: Linux (recommended for WPE/Cerbero bootstrap & NDK cross-compilation)
- **JDK**: Java 17
- **Android SDK & NDK**:
  - Compile/Target SDK: `35` (Min SDK: `31`)
  - Build Tools: `35.0.0`
  - NDK: `29.0.14206865`
- **Rust Toolchain** (if rebuilding `rust/adblock-ffi`):
  - `rustup target add aarch64-linux-android`
  - `cargo-ndk` (or NDK linker configured for `aarch64-linux-android`)
- **Bootstrap dependencies**: `python3`, `readelf`, `tar`, `git`

---

## Building from Source

### 1. Clone the repository

```bash
git clone https://github.com/<your-username>/zero-browser.git
cd zero-browser
```

### 2. Fetch WPE WebKit & GStreamer dependencies

Run the bootstrap script to download prebuilt WPE WebKit & GStreamer binaries:

```bash
./tools/scripts/bootstrap.py
```

*(Optional: pass `--build` to cross-compile dependencies from source via Cerbero, or `--arch=arm64` / `--arch=x86_64`.)*

### 3. Set up Android SDK / NDK

Ensure `ANDROID_HOME` is set (default: `$HOME/Android/Sdk`). If you don't have the NDK installed, you can use:

```bash
./tools/scripts/install-android-ndk.sh
```

### 4. (Optional) Build the Rust Adblock FFI library

If you modify `rust/adblock-ffi`, rebuild the `aarch64-linux-android` shared library:

```bash
cd rust/adblock-ffi
cargo ndk -t arm64-v8a build --release
cd ../..
```

### 5. Run Lint & Unit Tests

```bash
./gradlew :apps:zero:lintDebug :wpeview:lintDebug :apps:zero:testDebugUnitTest
```

### 6. Build Debug APK

```bash
./gradlew :apps:zero:assembleDebug
```

Install on a connected `arm64-v8a` device:

```bash
adb install -r apps/zero/build/outputs/apk/debug/zero-arm64-v8a-debug.apk
```

### 7. Build & Sign Release APK

Use the provided release script (runs lint, unit tests, builds `assembleRelease`, runs `zipalign`, and signs with `apksigner`):

```bash
./build_release.sh
```

The signed APK will be output to `dist/zero-browser-v<version>-arm64-v8a-release.apk`.

> **Note:** On the first run, if `keystore.properties` is not present, `build_release.sh` generates a new `release-keystore.jks` and `keystore.properties` (both are gitignored). Back them up securely.

---

## License

This project is licensed under the **LGPLv2.1** — see [LICENSE.md](LICENSE.md) and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for third-party attributions.
