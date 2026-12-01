#!/usr/bin/env bash
set -euo pipefail

PKG="org.zero.browser"
SITES=(
  "https://www.bbc.com/news"
  "https://en.wikipedia.org/wiki/World_War_II"
  "https://www.reddit.com/r/technology/"
)
NAMES=("BBC News" "Wikipedia WWII" "Reddit Tech")

for idx in "${!SITES[@]}"; do
  url="${SITES[$idx]}"
  name="${NAMES[$idx]}"
  echo "=========================================="
  echo "Site $((idx+1)): $name ($url)"
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -d "$url" "$PKG" >/dev/null
  load_ms="timeout"
  for _ in $(seq 1 30); do
    sleep 1
    line="$(adb logcat -d | grep -F "ZeroPerf: PageLoadMs=" | tail -n 1 || true)"
    if [[ -n "$line" ]]; then
      load_ms="$(echo "$line" | sed -n 's/.*PageLoadMs=\([^ ]*\).*/\1/p')"
      break
    fi
  done
  echo "PageLoadMs: $load_ms"
  sleep 2

  for run in 1 2 3; do
    echo "--- $name Run $run/3 (30s fixed scroll) ---"
    adb shell dumpsys gfxinfo "$PKG" reset >/dev/null
    end_ts=$((SECONDS + 30))
    while [[ $SECONDS -lt $end_ts ]]; do
      adb shell input swipe 540 1800 540 600 180
      adb shell input swipe 540 600 540 1800 180
    done
    adb shell dumpsys gfxinfo "$PKG" framestats | grep -E "Total frames rendered|Janky frames:|50th percentile|90th percentile|95th percentile|99th percentile|Number High input latency"
  done
done

echo "=========================================="
echo "Opening TestUFO for rAF fps check..."
adb shell am start -a android.intent.action.VIEW -d "https://www.testufo.com" "$PKG" >/dev/null
echo "Done! Read TestUFO fps on screen and paste the output above."
