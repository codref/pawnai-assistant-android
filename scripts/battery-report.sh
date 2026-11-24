#!/usr/bin/env bash
# Pull the latest wake-word battery CSV from the phone and summarise it per phase.
# Drain comes from the battery charge counter (1 mAh steps) over screen-off, unplugged stretches:
# MIUI's CURRENT_NOW flips sign and is unreliable, and OFF phases are sampled sparsely because the
# CPU sleeps without a wakelock, so per-sample averages would be biased.
set -euo pipefail
cd "$(dirname "$0")/.."
ADB="${ADB:-adb}"; command -v "$ADB" >/dev/null || ADB=/opt/android-sdk/platform-tools/adb
DIR=/sdcard/Android/data/com.pawnai.assistant/files
f="${1:-}"
if [ -z "$f" ]; then
  f=$("$ADB" shell ls "$DIR" | tr -d '\r' | grep '^battery_.*\.csv$' | sort | tail -1)
  [ -n "$f" ] || { echo "no battery_*.csv on the phone"; exit 1; }
  "$ADB" pull "$DIR/$f" "$f" >/dev/null
fi
python3 -I - "$f" <<'PY'
import csv, sys
rows = list(csv.DictReader(open(sys.argv[1])))
num = ("t_s", "charge_uah", "cpu_ms", "chunks", "inferred", "detections")
for r in rows:
    for k in num: r[k] = int(r[k])
acc, prev = {}, None
for r in rows:
    ok = prev and prev["phase"] == r["phase"] and "true" not in (r["screen_on"], prev["screen_on"], r["charging"], prev["charging"])
    if ok:
        a = acc.setdefault(r["phase"], dict(dt=0, dq=0, cpu=0, inf=0, chunks=0))
        a["dt"] += r["t_s"] - prev["t_s"]; a["dq"] += prev["charge_uah"] - r["charge_uah"]
        a["cpu"] += r["cpu_ms"] - prev["cpu_ms"]; a["inf"] += r["inferred"] - prev["inferred"]; a["chunks"] += r["chunks"] - prev["chunks"]
    prev = r
print(f"{sys.argv[1]}: {rows[-1]['t_s'] / 60:.0f} min, {rows[0]['charge_uah'] // 1000} → {rows[-1]['charge_uah'] // 1000} mAh, detections {rows[-1]['detections']}")
ma = {}
for p in ("OFF", "FULL", "GATED"):
    a = acc.get(p)
    if not a or not a["dt"]: continue
    ma[p] = a["dq"] / 1000 / (a["dt"] / 3600)
    print(f"{p:6s} {a['dt'] / 60:5.1f} min screen-off | {a['dq'] / 1000:4.0f} mAh → {ma[p]:5.1f} mA | CPU {a['cpu'] / a['dt'] / 10:5.1f}% of a core | wake model on {a['inf']}/{a['chunks']} chunks")
for p in ("FULL", "GATED"):
    if p in ma and "OFF" in ma:
        print(f"{p} costs {ma[p] - ma['OFF']:+.1f} mA over OFF (±~5 mA: 1 mAh counter steps)")
PY
