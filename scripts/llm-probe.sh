#!/usr/bin/env bash
# Download the candidate on-device LLMs, push them to the phone and run the LLM probe.
# Usage: scripts/llm-probe.sh            (phone connected over USB, screen unlocked)
set -euo pipefail
cd "$(dirname "$0")/.."
ADB="${ADB:-adb}"; command -v "$ADB" >/dev/null || ADB=/opt/android-sdk/platform-tools/adb
DEST=/sdcard/Android/data/com.pawnai.assistant/files/models
MODELS=(
  "litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm"     # 343 MB
  "litert-community/Qwen3.5-0.8B/resolve/main/Qwen3.5-0.8B_mixed48_h1024.litertlm"        # 487 MB
)
mkdir -p .models
for m in "${MODELS[@]}"; do
  f=".models/$(basename "$m")"
  [ -s "$f" ] || curl -L --fail -o "$f" "https://huggingface.co/$m"
done
./gradlew -q :app:installDebug
"$ADB" shell pm grant com.pawnai.assistant android.permission.RECORD_AUDIO || true
"$ADB" shell mkdir -p "$DEST"
for m in "${MODELS[@]}"; do "$ADB" push ".models/$(basename "$m")" "$DEST/"; done
"$ADB" logcat -c
"$ADB" shell am start -n com.pawnai.assistant/.MainActivity --es probe llm >/dev/null
echo "Running (several minutes; keep the screen on)…"
until "$ADB" logcat -d -s PawnSpike:I | grep -q "== done =="; do sleep 5; done
"$ADB" logcat -d -s PawnSpike:I | sed 's/^.*PawnSpike: //' | tee "llm-probe-$(date +%Y%m%d-%H%M).log"
