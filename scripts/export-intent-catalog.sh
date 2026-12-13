#!/usr/bin/env bash
# Write the intents, prompt and JSON schema the phone sends to pawn-server into the pawnai repo, for
# its scripts/eval_intents.py. Run after changing a skill's intents.
#   scripts/export-intent-catalog.sh [PAWNAI_REPO]
set -euo pipefail
cd "$(dirname "$0")/.."
dst="${1:-../pawnai}/scripts/android-intents.json"
./gradlew -q :edge:test --tests '*IntentCatalogTest.exportCatalog' --rerun
cp edge/build/intent-catalog.json "$dst"
echo "wrote $dst"
