#!/bin/bash
# Archives the app, signs it through Apple (cloud signing with the App Store Connect API key)
# and uploads it to App Store Connect, where it shows up in TestFlight.
# Needs ASC_KEY_ID, ASC_ISSUER_ID, ASC_KEY_P8 (the .p8 file's text) and BUILD_NUMBER in the environment.
# Runs on GitHub Actions and on Codemagic.
set -euo pipefail
cd "$(dirname "$0")/.."

TMP="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
KEY_PATH="$TMP/AuthKey_${ASC_KEY_ID}.p8"
printf '%s' "$ASC_KEY_P8" > "$KEY_PATH"
trap 'rm -f "$KEY_PATH"' EXIT

AUTH=(-allowProvisioningUpdates
      -authenticationKeyPath "$KEY_PATH"
      -authenticationKeyID "$ASC_KEY_ID"
      -authenticationKeyIssuerID "$ASC_ISSUER_ID")
ARCHIVE="$TMP/ExoPdf.xcarchive"

# The archive is built unsigned: signing it here would need a development profile, and Apple only makes
# those for teams with a registered iPhone. The export below signs it for the App Store (cloud signing).
xcodebuild archive \
  -project ExoPdf.xcodeproj -scheme ExoPdf -configuration Release \
  -destination 'generic/platform=iOS' \
  -archivePath "$ARCHIVE" \
  CURRENT_PROJECT_VERSION="${BUILD_NUMBER:?}" \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" | xcbeautify

xcodebuild -exportArchive \
  -archivePath "$ARCHIVE" \
  -exportOptionsPlist tools/ExportOptions.plist \
  -exportPath "$TMP/export" \
  "${AUTH[@]}" | xcbeautify

echo "Uploaded build $BUILD_NUMBER to App Store Connect."
