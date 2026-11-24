#!/usr/bin/env bash
# Pull the latest wake-word battery CSV from the phone and summarise it per phase.
# Only rows recorded while unplugged count (charging currents are meaningless).
set -euo pipefail
cd "$(dirname "$0")/.."
ADB="${ADB:-adb}"; command -v "$ADB" >/dev/null || ADB=/opt/android-sdk/platform-tools/adb
DIR=/sdcard/Android/data/com.pawnai.assistant/files
f=$("$ADB" shell ls "$DIR" | tr -d '\r' | grep '^battery_.*\.csv$' | sort | tail -1)
[ -n "$f" ] || { echo "no battery_*.csv on the phone"; exit 1; }
"$ADB" pull "$DIR/$f" "$f" >/dev/null
echo "$f"
awk -F, 'NR==1{next}
  { cpu_d = (prev_cpu=="" ? 0 : $6-prev_cpu); prev_cpu=$6 }
  $5=="false" { n[$2]++; cur[$2]+=$3; cpu[$2]+=cpu_d; t[$2]+=5; scr[$2]+=($12=="true") }
  { last_det=$11; last_inf=$8; last_chunks=$7 }
  END {
    for (p in n) printf "%-6s %4d samples (%3.0f min unplugged)  mean %7.1f mA  CPU %5.1f%% of one core  screen on %3.0f%%\n",
      p, n[p], t[p]/60, -cur[p]/n[p]/1000, cpu[p]/(t[p]*1000)*100, scr[p]/n[p]*100
    if (n["OFF"]) for (p in n) if (p!="OFF") printf "%-6s costs %+.1f mA over OFF ≈ %.1f%%/h of a 4500 mAh battery\n",
      p, (-cur[p]/n[p] + cur["OFF"]/n["OFF"])/1000, (-cur[p]/n[p] + cur["OFF"]/n["OFF"])/1000/4500*100
    printf "chunks %d, wake inferences %d, detections %d\n", last_chunks, last_inf, last_det
  }' "$f"
