#!/bin/bash
# Archives the app, signs it through Apple (cloud signing with the App Store Connect API key)
# and uploads it to App Store Connect, where it shows up in TestFlight.
# Needs ASC_KEY_ID, ASC_ISSUER_ID and ASC_KEY_P8 (the .p8 file's text) in the environment.
set -euo pipefail
cd "$(dirname "$0")/.."

KEY_PATH="$RUNNER_TEMP/AuthKey_${ASC_KEY_ID}.p8"
printf '%s' "$ASC_KEY_P8" > "$KEY_PATH"
trap 'rm -f "$KEY_PATH"' EXIT

AUTH=(-allowProvisioningUpdates
      -authenticationKeyPath "$KEY_PATH"
      -authenticationKeyID "$ASC_KEY_ID"
      -authenticationKeyIssuerID "$ASC_ISSUER_ID")
ARCHIVE="$RUNNER_TEMP/ExoPdf.xcarchive"

xcodebuild archive \
  -project ExoPdf.xcodeproj -scheme ExoPdf -configuration Release \
  -destination 'generic/platform=iOS' \
  -archivePath "$ARCHIVE" \
  CURRENT_PROJECT_VERSION="${BUILD_NUMBER:?}" \
  "${AUTH[@]}" | xcbeautify

xcodebuild -exportArchive \
  -archivePath "$ARCHIVE" \
  -exportOptionsPlist tools/ExportOptions.plist \
  -exportPath "$RUNNER_TEMP/export" \
  "${AUTH[@]}" | xcbeautify

echo "Uploaded build $BUILD_NUMBER to App Store Connect."
