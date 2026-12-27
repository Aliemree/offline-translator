#!/bin/bash
# Supertonic 3 official ONNX graphs -> the four MNN files the voice pack holds. Run in a work folder
# outside the repository that has the release files of https://huggingface.co/Supertone/supertonic-3
# at revision 3cadd1ee6394adea1bd021217a0e650ede09a323:
#   onnx/{duration_predictor,text_encoder,vector_estimator,vocoder}.onnx
# and a venv with MNN 3.6.2 (mnnconvert). Usage: ./convert.sh
#
# Precision per graph, chosen on six Turkish test sentences against the fp32 graphs with the same
# noise (see docs/DECISIONS.md): int8 weights everywhere raised the noise floor in pauses by about
# 25 dB and the treble of speech by about 3 dB, and an int8 vocoder alone still added hiss, so
# only the vector estimator, two thirds of the weights, is int8 (HQQ, blocks of 64). The duration
# predictor stays fp32, since it sets the length of every utterance; the text encoder and the
# vocoder store fp16 weights. mnnconvert does not write the same bytes twice, so
# make_supertonic_pack.py pins the files of the conversion that was measured.
set -euo pipefail
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "convert.sh: run it in a work folder outside the repository" >&2
  exit 2
fi
check() {
  [ "$(shasum -a 256 "$2" | cut -d' ' -f1)" = "$1" ] || { echo "$2: unexpected SHA-256" >&2; exit 1; }
}
check c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db onnx/duration_predictor.onnx
check c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff onnx/text_encoder.onnx
check 883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c onnx/vector_estimator.onnx
check 085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba onnx/vocoder.onnx
mkdir -p mnn
convert() {
  venv/bin/mnnconvert -f ONNX --modelFile "onnx/$1.onnx" --MNNModel "mnn/$1.mnn" --bizCode biz "${@:2}" > "mnn/$1.log" 2>&1
}
convert duration_predictor
convert text_encoder --fp16
convert vector_estimator --weightQuantBits 8 --hqq --weightQuantBlock 64
convert vocoder --fp16
shasum -a 256 mnn/*.mnn
