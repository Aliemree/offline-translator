#!/bin/bash
# Kraken all_arabic_scripts.mlmodel -> ONNX (opset 14) -> MNN with int8 weights,
# and its codec as JSON: the files make_kraken_pack.py packs.
# Needs a venv with kraken 7.3, torch 2.14.0, onnx 1.20.0, onnxruntime 1.32.0
# and MNN 3.6.2 (mnnconvert). Usage, in a work folder outside the repository:
#   ./convert.sh all_arabic_scripts.mlmodel
# Writes all_arabic_scripts.onnx, all_arabic_scripts_int8.mnn and
# all_arabic_scripts.codec.json next to the input and prints their SHA-256.
set -euo pipefail
IN=$1
STEM=${IN%.mlmodel}
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "convert.sh: run it in a work folder outside the repository" >&2
  exit 2
fi
venv/bin/python - "$IN" "$STEM" <<'EOF'
import json, sys
import numpy as np
import onnxruntime as ort
import torch
from kraken.lib import models

src, stem = sys.argv[1], sys.argv[2]
net = models.load_any(src)
seq = net.nn.nn.eval()


class Wrap(torch.nn.Module):
    def __init__(self, n):
        super().__init__()
        self.n = n

    def forward(self, x):
        out, _ = self.n(x, None)
        return out


w = Wrap(seq).eval()
x = torch.rand(1, 1, 120, 800)
with torch.no_grad():
    torch.onnx.export(w, x, f"{stem}.onnx", input_names=["x"], output_names=["logits"],
                      opset_version=14, dynamic_axes={"x": {3: "W"}, "logits": {3: "T"}}, dynamo=False)
sess = ort.InferenceSession(f"{stem}.onnx")
for width in (333, 800, 1500):
    x = torch.rand(1, 1, 120, width)
    with torch.no_grad():
        ref = w(x).numpy()
    got = sess.run(None, {"x": x.numpy()})[0]
    print("width", width, "max |diff|", float(np.abs(ref - got).max()))
# Every label of this model is one class; class 0 is the CTC blank.
l2c = net.nn.codec.l2c
assert all(len(k) == 1 for k in l2c), "multi-class labels are not supported"
codec = {str(k[0]): v for k, v in sorted(l2c.items())}
with open(f"{stem}.codec.json", "w") as f:
    json.dump(codec, f, ensure_ascii=False)
EOF
venv/bin/mnnconvert -f ONNX --modelFile "$STEM.onnx" --MNNModel "${STEM}_int8.mnn" --bizCode biz \
  --weightQuantBits 8 > "${STEM}_int8.log" 2>&1
shasum -a 256 "$IN" "$STEM.onnx" "${STEM}_int8.mnn" "$STEM.codec.json"
