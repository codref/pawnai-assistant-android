#!/usr/bin/env bash
# Fetch the on-device voice (sherpa-onnx + Kokoro v1.0 fp32) and push the model to the phone.
# Usage: scripts/fetch-voice.sh        (needs gh; phone connected over USB, app installed once)
set -euo pipefail
cd "$(dirname "$0")/.."
ADB="${ADB:-adb}"; command -v "$ADB" >/dev/null || ADB=/opt/android-sdk/platform-tools/adb
SHERPA=1.13.8  # last release with espeak-ng (Italian phonemes); 2.x dropped it
AAR="sherpa-onnx-static-link-onnxruntime-$SHERPA.aar"   # 36 MB; onnxruntime linked inside, no clash
MODEL=kokoro-multi-lang-v1_0   # 333 MB; fp32 is faster than int8 on the Dimensity 920 (RTF 1.25 vs 1.6)
DL=.models/dl-sherpa
mkdir -p "$DL" app/libs
[ -s "app/libs/$AAR" ] || { gh release download "v$SHERPA" -R k2-fsa/sherpa-onnx -p "$AAR" -D "$DL" --clobber; cp "$DL/$AAR" app/libs/; }
if [ ! -s "$DL/$MODEL/voices.bin" ]; then
  [ -s "$DL/$MODEL.tar.bz2" ] || gh release download tts-models -R k2-fsa/sherpa-onnx -p "$MODEL.tar.bz2" -D "$DL" --clobber
  tar xjf "$DL/$MODEL.tar.bz2" -C "$DL"
fi
DEST=/sdcard/Android/data/com.pawnai.assistant/files/models/kokoro
"$ADB" shell mkdir -p "$DEST"
for f in model.onnx voices.bin tokens.txt lexicon-us-en.txt espeak-ng-data; do
  "$ADB" push "$DL/$MODEL/$f" "$DEST/"
done
"$ADB" shell rm -f "$DEST/model.int8.onnx"
echo "Kokoro pushed to $DEST"
