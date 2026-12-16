#!/usr/bin/env bash
# Downloads the Vosk English model (~40 MB) into the app's assets so it ships inside the APK.
# Swap MODEL for a bigger one (e.g. vosk-model-en-us-0.22-lgraph, ~128 MB) for better accuracy.
set -euo pipefail
MODEL="${MODEL:-vosk-model-small-en-us-0.15}"
DEST="app/src/main/assets/model-en-us"
cd "$(dirname "$0")"
tmp=$(mktemp -d)
curl -L "https://alphacephei.com/vosk/models/${MODEL}.zip" -o "$tmp/m.zip"
unzip -q "$tmp/m.zip" -d "$tmp"
rm -rf "$DEST" && mkdir -p "$DEST"
cp -r "$tmp/$MODEL/." "$DEST/"
# StorageService uses this file to know when to re-unpack the model after an update
echo "$MODEL-$(date +%s)" > "$DEST/uuid"
rm -rf "$tmp"
echo "Model installed in $DEST"
