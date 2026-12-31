#!/usr/bin/env bash
# Fetches ONNX Runtime for iOS from NuGet, verifies it against the SHA-512 that NuGet
# publishes, and unpacks onnxruntime.xcframework into ios/Frameworks (git-ignored).
#
# Version 1.22.0 matches Android's com.microsoft.onnxruntime:onnxruntime-android:1.22.0.
# NuGet is used because the CocoaPods host download.onnxruntime.ai served a certificate
# for *.azureedge.net instead of its own name (checked 31 December 2026), so the
# onnxruntime-objc pod cannot be installed. Run from anywhere: scripts/fetch_onnxruntime_ios.sh
set -euo pipefail

VERSION=1.22.0
SHA512='zb3eqkL6hHPGzZgArsuTH9VWdUs4ooKTJHBXF6ZZfQsPvzModaAEv3u69zwtqKuwUJ/DPc8i+uKoyXMzdwqrPg=='
URL="https://api.nuget.org/v3-flatcontainer/microsoft.ml.onnxruntime/$VERSION/microsoft.ml.onnxruntime.$VERSION.nupkg"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CACHE="$ROOT/.models/onnxruntime-$VERSION.nupkg"
DEST="$ROOT/ios/Frameworks"

digest() { openssl dgst -sha512 -binary "$1" | base64; }

mkdir -p "$ROOT/.models"
if [ ! -f "$CACHE" ] || [ "$(digest "$CACHE")" != "$SHA512" ]; then
  for attempt in 1 2 3 4 5 6; do
    curl -fsSL -C - --speed-limit 10000 --speed-time 30 --retry 3 -o "$CACHE" "$URL" && break
    echo "Download interrupted (attempt $attempt), resuming" >&2
    sleep 3
  done
fi
if [ "$(digest "$CACHE")" != "$SHA512" ]; then
  echo "SHA-512 does not match NuGet's published value; artifact rejected" >&2
  rm -f "$CACHE"
  exit 1
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
unzip -q "$CACHE" 'runtimes/ios/native/onnxruntime.xcframework.zip' -d "$WORK"
mkdir -p "$DEST"
rm -rf "$DEST/onnxruntime.xcframework"
unzip -q "$WORK/runtimes/ios/native/onnxruntime.xcframework.zip" -d "$DEST"

# Swift imports the C API through this module. Importing it also links the static
# library, libc++ and CoreML, the same libraries the onnxruntime-c pod declares.
cat > "$DEST/module.modulemap" <<'EOF'
module onnxruntime_c {
    header "onnxruntime.xcframework/ios-arm64/onnxruntime.framework/Headers/onnxruntime_c_api.h"
    link framework "onnxruntime"
    link framework "CoreML"
    link "c++"
    export *
}
EOF

echo "ONNX Runtime $VERSION for iOS is in $DEST"
