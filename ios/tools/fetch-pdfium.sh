#!/bin/bash
# Downloads PDFium for iOS (the same build the Windows app uses) and makes ios/Vendor/pdfium.xcframework
# (iPhone + simulator) plus ios/Vendor/pdfium/include. Run on the build Mac before `xcodegen generate`.
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION="${PDFIUM_VERSION:-chromium/8206}"
BASE="https://github.com/bblanchon/pdfium-binaries/releases/download/$VERSION"
VENDOR="Vendor"
if [ -d "$VENDOR/pdfium.xcframework" ]; then echo "PDFium already here."; exit 0; fi
TMP="$(mktemp -d)"
for slice in device-arm64 simulator-arm64 simulator-x64; do
  mkdir -p "$TMP/$slice"
  curl -fsSL "$BASE/pdfium-ios-$slice.tgz" | tar xz -C "$TMP/$slice"
done
# One simulator framework holding both Mac architectures.
cp -R "$TMP/simulator-arm64/lib/pdfium.framework" "$TMP/sim.framework"
lipo -create "$TMP/simulator-arm64/lib/pdfium.framework/pdfium" "$TMP/simulator-x64/lib/pdfium.framework/pdfium" \
  -output "$TMP/sim.framework/pdfium"
mkdir -p "$TMP/simulator" && mv "$TMP/sim.framework" "$TMP/simulator/pdfium.framework"
mkdir -p "$VENDOR/pdfium"
xcodebuild -create-xcframework \
  -framework "$TMP/device-arm64/lib/pdfium.framework" \
  -framework "$TMP/simulator/pdfium.framework" \
  -output "$VENDOR/pdfium.xcframework"
cp -R "$TMP/device-arm64/include" "$VENDOR/pdfium/include"
cp "$TMP/device-arm64/LICENSE" "$VENDOR/pdfium/LICENSE"
rm -rf "$TMP"
echo "PDFium $VERSION ready in ios/$VENDOR."
