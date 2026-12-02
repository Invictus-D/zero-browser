# Third-Party Licenses & Attributions

Zero Browser (`org.zero.browser`) is licensed under the **GNU Lesser General Public License v2.1 (LGPLv2.1)** — see [LICENSE.md](LICENSE.md).

This project uses the following open-source libraries, engines, and runtime resources:

## Browser Engine & Platform
- **WPE Android (`wpeview`)** — [Igalia/wpe-android](https://github.com/Igalia/wpe-android) — **LGPLv2.1**
- **WPE WebKit** — [wpewebkit.org](https://wpewebkit.org/) — **LGPLv2.1 / BSD**
- **GStreamer** — [gstreamer.freedesktop.org](https://gstreamer.freedesktop.org/) — **LGPLv2.1+**

## Rust Native Adblock FFI (`rust/adblock-ffi`)
- **`adblock` (`brave/adblock-rust`)** — [github.com/brave/adblock-rust](https://github.com/brave/adblock-rust) — **MPL-2.0**
- **`base64`** — [github.com/marshallpierce/rust-base64](https://github.com/marshallpierce/rust-base64) — **MIT / Apache-2.0**
- **`serde_json`** — [github.com/serde-rs/json](https://github.com/serde-rs/json) — **MIT / Apache-2.0**

## Android / Kotlin Dependencies
- **AndroidX (`appcompat`, `core-ktx`, `work-runtime-ktx`, `annotation`, etc.)** — **Apache-2.0**
- **Material Components for Android (`com.google.android.material:material`)** — **Apache-2.0**
- **Khronos OpenXR Loader for Android (`org.khronos.openxr:openxr_loader_for_android`)** — **Apache-2.0**
- **JUnit 4 (`junit:junit`)** *(test dependency)* — **EPL-1.0**

## Runtime Filter Lists (`FilterListUpdater`)
Fetched at runtime by the user's device (not redistributed in source):
- **EasyList & EasyPrivacy / Regional Lists** — [easylist.to](https://easylist.to/) — **GPLv3 / CC BY-SA 3.0**
- **uBlock Origin `uAssets`** — [github.com/uBlockOrigin/uAssets](https://github.com/uBlockOrigin/uAssets) — **GPLv3**
- **Peter Lowe's Ad and Tracking Server List** — [pgl.yoyo.org/adservers](https://pgl.yoyo.org/adservers/) — **CC BY-SA / Permissive**
