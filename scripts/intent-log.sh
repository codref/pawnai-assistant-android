#!/usr/bin/env bash
# Pull the phone's intent log (what the fast path missed, and why) and print it, oldest first.
#   scripts/intent-log.sh             readable list
#   scripts/intent-log.sh --fixtures  unlabelled lines for pawnai contracts/utterances/misheard.fixtures
# It holds what you said to Pawn, conversations included: pick and label lines by hand before committing.
set -euo pipefail
ADB="${ADB:-adb}"; command -v "$ADB" >/dev/null || ADB=/opt/android-sdk/platform-tools/adb
DIR=/sdcard/Android/data/com.pawnai.assistant/files/logs
"$ADB" get-state >/dev/null
"$ADB" exec-out "cat $DIR/intent.jsonl.1 $DIR/intent.jsonl 2>/dev/null || true" | python3 -I -c '
import json, sys, time
seen = set()
for raw in sys.stdin:
    try: t = json.loads(raw)
    except ValueError: continue
    if sys.argv[1:] == ["--fixtures"]:
        text = t["text"].replace("|", " ").replace("#", " ").strip()
        if (t["lang"], text) not in seen: print(t["lang"], "|", text, "| ?")
        seen.add((t["lang"], text))
        continue
    when = time.strftime("%d/%m %H:%M", time.localtime(t["at"] / 1000))
    why = "; ".join(t.get("local_first", []) + t.get("skipped", []))
    print(when, t["lang"], repr(t["text"]), "->", t["route"], t.get("intent", ""), f"[{why}]" if why else "")
' "$@"
