# Smoothness Engine Patches (`perf/smoothness-engine`)

This directory contains the rebase-friendly `git format-patch` series applied on top of `audit/release-prep` (`69ddd1622`) for 120Hz frame pacing, unbuffered touch input, touch prediction, UI-thread hygiene, and centralized scroll physics tuning.

## Rebuild Test APK (Optimized Native Code)

### Cloud (GitHub Actions)
Push `perf/smoothness-engine` (or trigger **Build** via `workflow_dispatch` with `build_type: Debug` in `.github/workflows/build.yml`). It uses `ccache` + cached WPE/Cargo dependencies and uploads the `zero-browser-Debug` APK artifact.

### Local / Remote VM
```bash
# 1. Fetch WPEWebKit 2.55.0.10 dependencies (if not already present)
python3 tools/scripts/bootstrap.py -a arm64

# 2. Build Rust adblock library (if modified)
(cd rust/adblock-ffi && cargo ndk -t arm64-v8a -o ../../wpeview/src/main/jniLibs build --release)

# 3. Build debug-signed test APK (native targets compile with -O2 -flto=thin -DNDEBUG)
./gradlew :apps:zero:assembleDebug

# 4. Install on CMF Phone 1
adb install -r apps/zero/build/outputs/apk/debug/zero-arm64-v8a-debug.apk
```

## Rebuilding `libWPEWebKit-2.0.so` from Source (Next Step for < 2% Jank / <= 8.3ms p95)
`wpe-android` currently consumes prebuilt `wpewebkit-android-arm64-2.55.0.10.tar.xz` via `tools/scripts/bootstrap.py`. Modifying WebKit's internal `ThreadedCompositor` / `ThreadedScrollingTree` / `ScrollAnimator` / Skia tile pre-raster logic requires building WPE WebKit via Cerbero (`https://github.com/Igalia/wpe-android-cerbero.git`, ~30–50 GB disk, multi-hour build — recommended on a larger cloud runner or dedicated VM rather than a standard free GitHub runner).
