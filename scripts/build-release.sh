#!/usr/bin/env bash
# Build, test and verify a signed LightChat release APK.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

missing=0
for name in LIGHTCHAT_RELEASE_STORE_FILE LIGHTCHAT_RELEASE_STORE_PASSWORD LIGHTCHAT_RELEASE_KEY_ALIAS LIGHTCHAT_RELEASE_KEY_PASSWORD; do
  if [[ -z "${!name:-}" ]]; then
    echo "Missing signing variable: $name" >&2
    missing=1
  fi
done
if [[ "$missing" -ne 0 ]]; then
  echo "Set all four LIGHTCHAT_RELEASE_* variables in a private environment; never commit signing material." >&2
  exit 1
fi
if [[ ! -f "$LIGHTCHAT_RELEASE_STORE_FILE" ]]; then
  echo "Release keystore not found: $LIGHTCHAT_RELEASE_STORE_FILE" >&2
  exit 1
fi

VERSION="$(sed -n 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' "$ROOT/app/build.gradle.kts" | head -n1)"
if [[ -z "$VERSION" ]]; then
  echo "Cannot read versionName from app/build.gradle.kts" >&2
  exit 1
fi

./gradlew --no-daemon testDebugUnitTest lintDebug assembleRelease "$@"

SOURCE_APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
DEST_APK="$ROOT/dist/qingyu-$VERSION-release.apk"
if [[ ! -f "$SOURCE_APK" ]]; then
  echo "Signed release APK was not produced at $SOURCE_APK. Check release signing configuration." >&2
  exit 1
fi
mkdir -p "$ROOT/dist"
cp "$SOURCE_APK" "$DEST_APK"
echo "Signed release APK: $DEST_APK"
bash "$ROOT/scripts/verify-apk.sh" "$DEST_APK"
