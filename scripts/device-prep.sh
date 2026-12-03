#!/usr/bin/env bash
# Prepare the phone for a measurement walk over adb.
# Usage: scripts/device-prep.sh [package]   (default: pt.ulr.probe.debug)
# Run it once per phone (and again after an app reinstall or OS update).
set -euo pipefail
PKG="${1:-pt.ulr.probe.debug}"

adb get-state >/dev/null || { echo "No phone found: connect it and enable USB debugging." >&2; exit 1; }
echo "Preparing $(adb shell getprop ro.product.model | tr -d '\r') for $PKG"

# Runtime permissions the app needs (the app also asks for them on first start).
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_PHONE_STATE POST_NOTIFICATIONS; do
  adb shell pm grant "$PKG" "android.permission.$p" 2>/dev/null || echo "  could not grant $p"
done

# Keep Android from throttling or killing the app during long screen-off walks.
adb shell dumpsys deviceidle whitelist "+$PKG"
adb shell cmd appops set "$PKG" RUN_IN_BACKGROUND allow
adb shell cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND allow
adb shell am set-standby-bucket "$PKG" active

# Wi-Fi off so tests can only use the 5G cell (the app refuses to start with Wi-Fi on).
if adb shell 'command -v su >/dev/null 2>&1'; then
  adb shell su -c 'svc wifi disable' && echo "Wi-Fi disabled (root)"
  # Record the routing rules once, to check which interface carries traffic bound to the cell IP.
  adb shell su -c 'ip rule show' > "ip-rule-$(date +%Y%m%dT%H%M%S).txt" && echo "Saved ip rule output"
else
  adb shell svc wifi disable 2>/dev/null && echo "Wi-Fi disabled" || echo "Turn Wi-Fi off on the phone."
fi

echo "Done. Battery optimisation whitelist:"
adb shell dumpsys deviceidle whitelist | grep "$PKG" || echo "  (not listed: check the commands above)"
