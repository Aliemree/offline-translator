#!/bin/bash
# EMA Lightning release weights -> the four MNN files the voice pack holds. Run in a work folder
# outside the repository that has:
#   weights/ema.pt, weights/decoder.pt from
#     https://huggingface.co/canberkkkkkk/ema-lightning/resolve/1ff3873991abec587ec6fc68e95df4e72b9d297a/{ema.pt,decoder.pt}
#   ema-lightning/ a clone of https://github.com/canberk7/ema-lightning at d4ea0b54a8da3ad719541aad6365988579aa01af (1.3.0)
# and a venv with torch 2.16.0, onnx 1.24.0, onnxruntime 1.32.0 and MNN 3.6.2 (mnnconvert). Usage: ./convert.sh
#
# export_onnx.py writes text, align, step and decoder graphs and checks them against PyTorch; the
# attention's IsNaN guard is then removed (../antalia/strip_isnan.py) and every graph is converted
# in fp32. mnnconvert does not write the same bytes twice, so make_ema_pack.py pins the files of the
# conversion that was measured.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "convert.sh: run it in a work folder outside the repository" >&2
  exit 2
fi
check() {
  [ "$(shasum -a 256 "$2" | cut -d' ' -f1)" = "$1" ] || { echo "$2: unexpected SHA-256" >&2; exit 1; }
}
check 95aec03dafbe0e1d69bca774ab597c779464729a14bc99bfcb52480090c7dfe6 weights/ema.pt
check 9595819b173f411340f63d11332695121a97f8bf1f6d8b6fef0b21cf99c7ad67 weights/decoder.pt
[ "$(git -C ema-lightning rev-parse HEAD)" = d4ea0b54a8da3ad719541aad6365988579aa01af ] || { echo "ema-lightning is not at 1.3.0" >&2; exit 1; }
PYTHONPATH=ema-lightning/src venv/bin/python "$HERE/export_onnx.py" --weights weights --out onnx
mkdir -p mnn
for g in text align step decoder; do
  venv/bin/python "$HERE/../antalia/strip_isnan.py" "onnx/$g.onnx" "onnx/$g.nonan.onnx"
  venv/bin/mnnconvert -f ONNX --modelFile "onnx/$g.nonan.onnx" --MNNModel "mnn/$g.mnn" --bizCode biz > "mnn/$g.log" 2>&1
done
shasum -a 256 onnx/*.onnx mnn/*.mnn
