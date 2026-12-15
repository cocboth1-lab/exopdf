#!/bin/bash
# Takes App Store-size screenshots in the simulators: iPhone 6.9", iPad 13" and iPhone Duo.
#   ios/tools/screenshots.sh <ExoPdf.app (simulator build)> <output folder> "Device name=slug" ...
# SIM_RUNTIME picks the iOS version, for example iOS-26-5; left empty, the newest installed iOS is used.
# A device that this Mac doesn't have is skipped, not an error.
set -euo pipefail
APP="$1"
OUT="$2"
shift 2
RUNTIME="${SIM_RUNTIME:-}"
mkdir -p "$OUT"

udid_for() {
  xcrun simctl list devices available --json | python3 -c '
import json, sys
name, runtime = sys.argv[1], sys.argv[2]
devices = json.load(sys.stdin)["devices"]
found = [(key, d["udid"]) for key, group in devices.items() if "iOS" in key and (not runtime or key.endswith(runtime))
         for d in group if d["name"] == name]
def ver(key): return [int(p) for p in key.rsplit("iOS-", 1)[-1].split("-") if p.isdigit()]
print(max(found, key=lambda f: ver(f[0]))[1] if found else "")
' "$1" "$RUNTIME"
}

# Saves a screenshot. Devices with two screens (iPhone Duo) get one picture per screen: name-d<N>.png.
capture() {
  local udid="$1" file="$2" err displays
  if err="$(xcrun simctl io "$udid" screenshot "$file" 2>&1 >/dev/null)"; then return 0; fi
  displays="$(printf '%s\n' "$err" | sed -n 's/.*--display=\([0-9][0-9]*\).*/\1/p')"
  if [ -z "$displays" ]; then echo "$err" >&2; return 0; fi
  for d in $displays; do
    xcrun simctl io "$udid" screenshot --display="$d" "${file%.png}-d$d.png" >/dev/null || true
  done
}

shoot() {
  local name="$1" slug="$2" udid
  udid="$(udid_for "$name")"
  if [ -z "$udid" ]; then echo "== $name: not on this Mac, skipped"; return 0; fi
  echo "== $name ($udid)"
  xcrun simctl boot "$udid" 2>/dev/null || true
  xcrun simctl bootstatus "$udid" -b >/dev/null
  xcrun simctl status_bar "$udid" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4 || true
  xcrun simctl install "$udid" "$APP"
  for screen in home reader; do
    xcrun simctl terminate "$udid" app.exopdf 2>/dev/null || true
    xcrun simctl launch "$udid" app.exopdf -ExoDemo YES -ExoScreen "$screen" >/dev/null
    sleep 8
    capture "$udid" "$OUT/$slug-$screen.png"
  done
  # Night palette too, on the iPhone only.
  if [ "$slug" = "iphone" ]; then
    xcrun simctl ui "$udid" appearance dark || true
    xcrun simctl terminate "$udid" app.exopdf 2>/dev/null || true
    xcrun simctl launch "$udid" app.exopdf -ExoDemo YES -ExoScreen home >/dev/null
    sleep 6
    capture "$udid" "$OUT/$slug-home-dark.png"
    xcrun simctl ui "$udid" appearance light || true
  fi
  xcrun simctl shutdown "$udid" || true
}

for pair in "$@"; do
  shoot "${pair%%=*}" "${pair##*=}"
done
ls -la "$OUT"
