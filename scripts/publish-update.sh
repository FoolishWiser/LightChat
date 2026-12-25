#!/usr/bin/env bash
# Stage a signed APK and its update.json for the public updates branch.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

VERSION="$(sed -n 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n1)"
VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*\([0-9][0-9]*\).*/\1/p' app/build.gradle.kts | head -n1)"
MIN_SDK="$(sed -n 's/^[[:space:]]*minSdk[[:space:]]*=[[:space:]]*\([0-9][0-9]*\).*/\1/p' app/build.gradle.kts | head -n1)"
if [[ -z "$VERSION" || -z "$VERSION_CODE" || -z "$MIN_SDK" ]]; then
  echo "Cannot read versionName/versionCode/minSdk from app/build.gradle.kts" >&2
  exit 1
fi

APK="${LIGHTCHAT_RELEASE_APK:-$ROOT/dist/qingyu-$VERSION-release.apk}"
if [[ "$APK" != /* ]]; then APK="$ROOT/$APK"; fi
if [[ ! -f "$APK" ]]; then
  echo "Signed release APK not found: $APK" >&2
  echo "Run scripts/build-release.sh first (unsigned debug builds are not publishable)." >&2
  exit 1
fi
OUT="${LIGHTCHAT_UPDATE_OUT:-$ROOT/build/update-site}"
if [[ "$OUT" != /* ]]; then OUT="$ROOT/$OUT"; fi
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"

PYTHON="${PYTHON_BIN:-}"
if [[ -z "$PYTHON" ]]; then
  for candidate in python3 python; do
    if command -v "$candidate" >/dev/null 2>&1 && "$candidate" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 8) else 1)' >/dev/null 2>&1; then
      PYTHON="$candidate"
      break
    fi
  done
fi
if [[ -z "$PYTHON" ]]; then
  echo "Python 3.8+ is required to generate update.json (set PYTHON_BIN if needed)." >&2
  exit 1
fi

NOTES="${1:-轻语 $VERSION 正式发布：安全加固与双源更新。}"
APK_NAME="qingyu-$VERSION-release.apk"
# Replace only generated artifacts in the designated staging directory.
rm -f "$OUT/update.json" "$OUT/update.json.tmp" "$OUT"/*.apk "$OUT"/*.apk.part
cp "$APK" "$OUT/$APK_NAME"
"$PYTHON" scripts/generate_update_manifest.py \
  --apk "${OUT#"$ROOT"/}/$APK_NAME" \
  --output "${OUT#"$ROOT"/}/update.json" \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION" \
  --min-sdk "$MIN_SDK" \
  --notes "$NOTES"
echo "Staged for the updates branch: $OUT"
ls -lh "$OUT/update.json" "$OUT/$APK_NAME"
