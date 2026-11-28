#!/bin/sh
# Puts the quick estimate's two probe files into the APK's assets (app/src/main/assets/benchmark/probe/, not in git),
# checked against app/src/main/assets/benchmark/probe.json. They come from whisperbook-speaker-model's work folder:
# compress/probe.py writes work/probe/probe-cpu.onnx and bench/gpu/convert_probe.sh work/gpu/probe/encoder_T1024.dlc.
#
#   scripts/install-probes.sh [SPEAKER_MODEL_ROOT]    # default ../whisperbook-speaker-model
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
SRC=${1:-"$ROOT/../whisperbook-speaker-model"}
DEST="$ROOT/app/src/main/assets/benchmark/probe"
MANIFEST="$ROOT/app/src/main/assets/benchmark/probe.json"
mkdir -p "$DEST"
install_one() { # key source
  name=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['files'][sys.argv[2]]['name'])" "$MANIFEST" "$1")
  want=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['files'][sys.argv[2]]['sha256'])" "$MANIFEST" "$1")
  [ -f "$2" ] || { echo "missing $2" >&2; exit 1; }
  got=$(shasum -a 256 "$2" | cut -d' ' -f1)
  [ "$got" = "$want" ] || { echo "$2: sha256 $got, the manifest pins $want" >&2; exit 1; }
  cp "$2" "$DEST/$name.tmp" && mv "$DEST/$name.tmp" "$DEST/$name"
  echo "$want $name"
}
install_one cpu "$SRC/work/probe/probe-cpu.onnx"
install_one gpu "$SRC/work/gpu/probe/encoder_T1024.dlc"
