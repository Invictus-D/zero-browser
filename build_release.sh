#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT_DIR"

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
BUILD_TOOLS_DIR=""
if [[ -d "$SDK_ROOT/build-tools" ]]; then
    BUILD_TOOLS_DIR="$(find "$SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
fi
if [[ -z "$BUILD_TOOLS_DIR" || ! -x "$BUILD_TOOLS_DIR/zipalign" || ! -x "$BUILD_TOOLS_DIR/apksigner" ]]; then
    echo "ERROR: Could not locate zipalign and apksigner under $SDK_ROOT/build-tools" >&2
    exit 1
fi
ZIPALIGN="$BUILD_TOOLS_DIR/zipalign"
APKSIGNER="$BUILD_TOOLS_DIR/apksigner"

KEYSTORE_PROPS="$ROOT_DIR/keystore.properties"
KEYSTORE_PATH="${ZERO_KEYSTORE_PATH:-}"
KEYSTORE_ALIAS="${ZERO_KEYSTORE_ALIAS:-}"
KEYSTORE_PASSWORD="${ZERO_KEYSTORE_PASSWORD:-}"
KEY_PASSWORD="${ZERO_KEY_PASSWORD:-}"

if [[ -z "$KEYSTORE_PATH" && -f "$KEYSTORE_PROPS" ]]; then
    while IFS='=' read -r k v; do
        [[ -z "$k" || "$k" =~ ^# ]] && continue
        case "$k" in
            storeFile) KEYSTORE_PATH="$v" ;;
            keyAlias) KEYSTORE_ALIAS="$v" ;;
            storePassword) KEYSTORE_PASSWORD="$v" ;;
            keyPassword) KEY_PASSWORD="$v" ;;
        esac
    done < "$KEYSTORE_PROPS"
fi

if [[ -z "$KEYSTORE_PATH" || ! -f "$KEYSTORE_PATH" ]]; then
    KEYSTORE_PATH="$ROOT_DIR/release-keystore.jks"
    KEYSTORE_ALIAS="${KEYSTORE_ALIAS:-zero-release}"
    if [[ -z "$KEYSTORE_PASSWORD" ]]; then
        KEYSTORE_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
    fi
    KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"

    echo "Generating new release keystore at $KEYSTORE_PATH ..."
    keytool -genkeypair -v \
        -keystore "$KEYSTORE_PATH" \
        -storetype PKCS12 \
        -alias "$KEYSTORE_ALIAS" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -storepass "$KEYSTORE_PASSWORD" \
        -keypass "$KEY_PASSWORD" \
        -dname "CN=Zero Browser, OU=Mobile, O=Zero, L=Unknown, ST=Unknown, C=US"

    cat > "$KEYSTORE_PROPS" <<EOF
storeFile=$KEYSTORE_PATH
keyAlias=$KEYSTORE_ALIAS
storePassword=$KEYSTORE_PASSWORD
keyPassword=$KEY_PASSWORD
EOF
    chmod 600 "$KEYSTORE_PROPS" "$KEYSTORE_PATH"
    echo "IMPORTANT: Back up $KEYSTORE_PATH and $KEYSTORE_PROPS in a secure location!"
fi

if [[ -z "$KEYSTORE_ALIAS" || -z "$KEYSTORE_PASSWORD" ]]; then
    echo "ERROR: Missing keystore alias or password." >&2
    exit 1
fi
KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"

# Bump versionCode and versionName in gradle/libs.versions.toml
TOML_FILE="$ROOT_DIR/gradle/libs.versions.toml"
NEW_VERSION_NAME="$(python3 - "$TOML_FILE" <<'PY'
import re, sys
from pathlib import Path

path = Path(sys.argv[1])
text = path.read_text(encoding="utf-8")

code_m = re.search(r'^app-version-code\s*=\s*"(\d+)"', text, re.M)
name_m = re.search(r'^app-version-name\s*=\s*"([^"]+)"', text, re.M)
if not code_m or not name_m:
    raise SystemExit("Could not find app-version-code / app-version-name in libs.versions.toml")

new_code = int(code_m.group(1)) + 1
parts = name_m.group(1).split(".")
if len(parts) == 2:
    parts.append("1")
else:
    parts[-1] = str(int(parts[-1]) + 1)
new_name = ".".join(parts)

text = re.sub(r'^app-version-code\s*=\s*"\d+"', f'app-version-code = "{new_code}"', text, flags=re.M)
text = re.sub(r'^app-version-name\s*=\s*"[^"]+"', f'app-version-name = "{new_name}"', text, flags=re.M)
path.write_text(text, encoding="utf-8")
print(new_name)
PY
)"
echo "Bumped versionName to $NEW_VERSION_NAME"

echo "Cleaning build..."
./gradlew clean

echo "Running lint and unit tests..."
./gradlew :apps:zero:lintDebug :wpeview:lintDebug :apps:zero:testDebugUnitTest

echo "Building release APK..."
./gradlew :apps:zero:assembleRelease

UNSIGNED_APK="$(find "$ROOT_DIR/apps/zero/build/outputs/apk/release" -name "*-unsigned.apk" | head -n 1)"
if [[ -z "$UNSIGNED_APK" || ! -f "$UNSIGNED_APK" ]]; then
    echo "ERROR: Unsigned release APK not found under apps/zero/build/outputs/apk/release" >&2
    exit 1
fi

mkdir -p "$ROOT_DIR/dist"
ALIGNED_APK="$ROOT_DIR/apps/zero/build/outputs/apk/release/zero-aligned.apk"
FINAL_APK="$ROOT_DIR/dist/zero-browser-v${NEW_VERSION_NAME}-arm64-v8a-release.apk"

"$ZIPALIGN" -p -f 4 "$UNSIGNED_APK" "$ALIGNED_APK"
"$APKSIGNER" sign \
    --ks "$KEYSTORE_PATH" \
    --ks-key-alias "$KEYSTORE_ALIAS" \
    --ks-pass "pass:$KEYSTORE_PASSWORD" \
    --key-pass "pass:$KEY_PASSWORD" \
    --out "$FINAL_APK" \
    "$ALIGNED_APK"
rm -f "$ALIGNED_APK"

echo "Verifying signed APK..."
"$APKSIGNER" verify --verbose "$FINAL_APK"

echo "Release APK produced: $FINAL_APK"
