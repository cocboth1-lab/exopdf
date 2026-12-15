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
    xcrun simctl io "$udid" screenshot "$OUT/$slug-$screen.png" >/dev/null
  done
  # Night palette too, on the iPhone only.
  if [ "$slug" = "iphone" ]; then
    xcrun simctl ui "$udid" appearance dark || true
    xcrun simctl terminate "$udid" app.exopdf 2>/dev/null || true
    xcrun simctl launch "$udid" app.exopdf -ExoDemo YES -ExoScreen home >/dev/null
    sleep 6
    xcrun simctl io "$udid" screenshot "$OUT/$slug-home-dark.png" >/dev/null
    xcrun simctl ui "$udid" appearance light || true
  fi
  xcrun simctl shutdown "$udid" || true
}

for pair in "$@"; do
  shoot "${pair%%=*}" "${pair##*=}"
done
ls -la "$OUT"
