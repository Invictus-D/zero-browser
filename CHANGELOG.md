# Changelog

All notable features and changes in **Zero Browser** (`org.zero.browser`).

## [1.0.7] - 2026-12-02

### Added
- **Site Shield & Safe Browsing**:
  - `SiteShieldPolicy` for per-site privacy shield controls.
  - `SafeBrowsingPolicy` for URL/navigation safety checks.
  - `SecureStorage` for protected local storage.
  - Unit tests covering `SiteShieldPolicyTest`, `SafeBrowsingPolicyTest`, and `SecureStorageTest`.
- **UI & Assets**:
  - Added `ic_arrow_forward` and `ic_offline_wifi` vector drawables.
  - Updated `ic_security_lock` and `ic_security_unlock` indicators.
- **Documentation**:
  - Added full Zero Browser overview, feature list, architecture, and build/release instructions in `README.md`.

### Changed
- **Adblock & Page Runtime (`rust/adblock-ffi`)**: Updated `lib.rs`, `page_runtime.rs`, and rebuilt `libzero_adblock.so` (`aarch64-linux-android`).
- **Privacy & Filter Updates**: Updated `ublock-builtin.txt`, `FilterListUpdater`, `FilterUpdateWorker`, `PrivacyDashboardDialog`, and `PrivacyScriptBuilder`.
- **Core Browser & WPE Bridge**: Updated `MainActivity`, `BrowserUrlResolver`, `ZeroBrowserApplication`, and `wpeview` C++/Java WebExtension bridge (`ZeroWebExtension.cpp`, `WebKitWebContext.cpp`, `WebKitWebView`, `WebView`).

### Removed
- Removed unused drawable assets and excluded Rust debug incremental build cache (`rust/adblock-ffi/target/debug/`) from git tracking.

---

## [1.0.5] - 2026-12-01

### Added
- **WPE WebKit Engine (`wpeview`)**: Hardware-accelerated WPE WebKit browser engine for Android (`arm64-v8a`) with custom `ZeroWebExtension` C++/JNI bridge.
- **Native Rust Ad & Tracker Blocker (`rust/adblock-ffi`)**: Built on `adblock` (`brave/adblock-rust`) via C-FFI (`libzero_adblock.so`), including `lib.rs`, `page_runtime.rs`, and `resources.rs` with built-in uBlock/EasyList rules (`ublock-builtin.txt`).
- **Privacy & Security Policies (`apps/zero`)**:
  - `HttpsFirstPolicy`: HTTPS-First navigation enforcement.
  - `WebRtcPrivacyPolicy`: WebRTC privacy/IP leak protection.
  - `BrowserMediaPermissionPolicy`: Media permission controls.
  - `BrowserPowerPolicy` & `BrowserSessionPolicy`: Power/battery and session management policies.
  - `PrivacyDashboardDialog` & `PrivacyDashboardStats`: Real-time privacy dashboard and tracker/ad blocking statistics.
  - `PrivacyScriptBuilder`: Runtime privacy script injection.
- **Background Filter Updates**: `FilterListUpdater`, `FilterUpdateWorker` (WorkManager), and `NotificationActionReceiver`.
- **Browser Core & Build Tooling**: `MainActivity`, `BrowserUrlResolver`, `ZeroBrowserApplication`, unit test suite, and automated `build_release.sh` (lint, unit tests, `assembleRelease`, `zipalign`, and `apksigner`).
