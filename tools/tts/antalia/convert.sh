#!/bin/bash
# Antalia-2 Mini 1.0.1 ONNX graphs (the release's browser export) -> the four MNN files the
# voice pack holds. Run in a work folder outside the repository that has the graphs of the Space
# cloud0day3/antalia-mini at revision b85000d2c360a531b403e6142829de6f0f858c71:
#   https://huggingface.co/spaces/cloud0day3/antalia-mini/resolve/b85000d2c360a531b403e6142829de6f0f858c71/models/{text,cond,flow,vocoder}.onnx
# and a venv with onnx 1.24.0 and MNN 3.6.2 (mnnconvert). Usage: ./convert.sh
#
# text, cond and flow stay fp32 so durations and mels are the release's; the vocoder stores its
# weights as fp16 (computed in fp32), as the release page's default "mixed" precision does. The
# attention's IsNaN guard is removed first (strip_isnan.py): MNN has no IsNaN op, and with batch 1
# and no padding the guard never changes a value. mnnconvert does not write the same bytes twice,
# so make_antalia_pack.py pins the files of the conversion that was measured.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "convert.sh: run it in a work folder outside the repository" >&2
  exit 2
fi
check() {
  local want=$1 file=$2
  [ "$(shasum -a 256 "$file" | cut -d' ' -f1)" = "$want" ] || { echo "$file: unexpected SHA-256" >&2; exit 1; }
}
check 6b74570a31734f9aebb121dce04a44f09c2aa0fbe0d299147c4506b4546b2ce8 text.onnx
check 55aa32749a8a6f8180f06694e9b36a10b2c632d8ecd250e04be6823bfc2b15ec cond.onnx
check 0ec1fca11bad905e8fba85c2855ae08042a0787e244d7cbc525059349ffc16a5 flow.onnx
check 4deec2f68e03e59b949a27c5bc4e775879625e836980cfe00d81408520dd3cfa vocoder.onnx
venv/bin/python "$HERE/strip_isnan.py" text.onnx text.nonan.onnx
venv/bin/python "$HERE/strip_isnan.py" flow.onnx flow.nonan.onnx
mkdir -p mnn
convert() {
  venv/bin/mnnconvert -f ONNX --modelFile "$1" --MNNModel "mnn/$2" --bizCode biz "${@:3}" > "mnn/$2.log" 2>&1
}
convert text.nonan.onnx text.mnn
convert cond.onnx cond.mnn
convert flow.nonan.onnx flow.mnn
convert vocoder.onnx vocoder.mnn --fp16
shasum -a 256 text.nonan.onnx flow.nonan.onnx mnn/*.mnn
