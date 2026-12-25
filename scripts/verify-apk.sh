#!/usr/bin/env bash
# Verify APK metadata, signature and zipalignment with Android SDK build-tools.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK" ]]; then
  echo "Set ANDROID_SDK_ROOT or ANDROID_HOME to an installed Android SDK." >&2
  exit 1
fi
if [[ ! -d "$SDK" && -f "$ROOT/local.properties" ]]; then
  SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | head -n1)"
fi
if [[ -z "${BUILD_TOOLS_DIR:-}" ]]; then
  if [[ ! -d "$SDK/build-tools" ]]; then
    echo "Android build-tools directory not found under: $SDK" >&2
    exit 1
  fi
  # Prefer the version requested by the app build. Some preview build-tools
  # releases report signature validity without printing certificate details.
  CONFIGURED_BUILD_TOOLS="$(sed -n 's/^[[:space:]]*buildToolsVersion[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' "$ROOT/app/build.gradle.kts" | head -n1)"
  if [[ -n "$CONFIGURED_BUILD_TOOLS" && -d "$SDK/build-tools/$CONFIGURED_BUILD_TOOLS" ]]; then
    BUILD_TOOLS_DIR="$SDK/build-tools/$CONFIGURED_BUILD_TOOLS"
  else
    BUILD_TOOLS_DIR="$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n1)"
  fi
fi
if [[ -z "$BUILD_TOOLS_DIR" || ! -x "$BUILD_TOOLS_DIR/apksigner" && ! -f "$BUILD_TOOLS_DIR/apksigner.bat" ]]; then
  echo "apksigner not found in build-tools: ${BUILD_TOOLS_DIR:-unset}" >&2
  exit 1
fi

# apksigner.bat runs under cmd.exe on Windows, which requires a Windows-style
# JAVA_HOME even when Git Bash was started with a POSIX-style path.
if [[ -f "$BUILD_TOOLS_DIR/apksigner.bat" ]]; then
  APKSIGNER="$BUILD_TOOLS_DIR/apksigner.bat"
  if [[ -n "${JAVA_HOME:-}" ]] && command -v cygpath >/dev/null 2>&1; then
    JAVA_HOME="$(cygpath -m "$JAVA_HOME")"
    export JAVA_HOME
  fi
else
  APKSIGNER="$BUILD_TOOLS_DIR/apksigner"
fi

VERSION="$(sed -n 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' "$ROOT/app/build.gradle.kts")"
if [[ -z "$VERSION" ]]; then
  echo "Cannot read versionName from app/build.gradle.kts" >&2
  exit 1
fi

if [[ "$#" -gt 0 ]]; then
  APKS=("$@")
else
  APKS=("$ROOT/dist/qingyu-$VERSION-release.apk")
fi

for apk in "${APKS[@]}"; do
  echo "===== $apk ====="
  if [[ ! -f "$apk" ]]; then
    echo "APK not found: $apk" >&2
    exit 1
  fi
  "$BUILD_TOOLS_DIR/aapt" dump badging "$apk" | grep -E "^(package:|sdkVersion:|targetSdkVersion:|uses-permission:|application-label:|launchable-activity:)"
  echo "--- signature ---"
  VERIFY_OUTPUT="$("$APKSIGNER" verify --verbose --print-certs "$apk" 2>&1)" || {
    printf '%s\n' "$VERIFY_OUTPUT" >&2
    echo "APK signature verification failed: $apk" >&2
    exit 1
  }
  printf '%s\n' "$VERIFY_OUTPUT" | tr -d '\r' | grep -E "Verified using|Signer #1 certificate (DN|SHA-256)|Verifies"
  if ! printf '%s\n' "$VERIFY_OUTPUT" | grep -q "Signer #1 certificate SHA-256"; then
    echo "Note: this apksigner version did not print the signer certificate fingerprint." >&2
  fi
  echo "--- zipalign ---"
  "$BUILD_TOOLS_DIR/zipalign" -c 4 "$apk" && echo "zipalign 4: OK"
  echo "--- dex / native libs / resources ---"
  unzip -l "$apk" | grep -E "classes[0-9]*\.dex|lib/|resources\.arsc|AndroidManifest\.xml" | head -20 || true
  echo
done
