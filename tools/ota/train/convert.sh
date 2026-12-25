#!/bin/bash
# Paddle inference dir -> ONNX (opset 14) -> MNN with int8 weights, the same
# steps translator-rs scripts/convert_ppocr_v6_mnn.py uses for the shipped models.
# Usage (in the work folder, next to venv/ with paddle2onnx 2.1.0 and MNN 3.6.2):
#   ./convert.sh export/<name> export/<name>_int8.mnn
# Paths are relative to the work folder: the script changes into its own
# folder and uses venv/bin. Inside the repository it stops (see train.sh).
set -euo pipefail
IN=$1 OUT=$2
cd "$(dirname "$0")"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "convert.sh: copy it to a work folder outside the repository first" >&2
  exit 2
fi
venv/bin/paddle2onnx --model_dir "$IN" --model_filename inference.json --params_filename inference.pdiparams \
  --save_file "$OUT.onnx" --opset_version 14 > "$OUT.p2o.log" 2>&1
venv/bin/mnnconvert -f ONNX --modelFile "$OUT.onnx" --MNNModel "$OUT" --bizCode biz --weightQuantBits 8 > "$OUT.mnn.log" 2>&1
shasum -a 256 "$OUT"
