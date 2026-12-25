#!/bin/bash
# Resumable CPU fine-tune on the developer machine (never part of the app).
# Copy this script, ota_rec_finetune.yml and convert.sh into a work folder
# outside the repository that holds: venv/ (paddlepaddle 3.3.1), PaddleOCR/
# (tag v3.3.0, c2b0390d), pretrain/arabic_PP-OCRv5_mobile_rec_pretrained.pdparams
# and data/ (make_rec_dataset.py output), then run it there. Inside the
# repository it stops: weights and the image set never enter git.
# Arguments are PaddleOCR overrides, with or without a leading -o
# (./train.sh -o Global.epoch_num=1 'Global.eval_batch_step=[0,200]').
# PaddleOCR keeps only the last -o list, so every override goes into one.
# Four threads at most; PaddleOCR writes output/ota_rec/latest every epoch and
# best_accuracy at every evaluation, and a rerun resumes from latest.
set -euo pipefail
cd "$(dirname "$0")"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "train.sh: copy it to a work folder outside the repository first" >&2
  exit 2
fi
export OMP_NUM_THREADS=4 MKL_NUM_THREADS=4 OPENBLAS_NUM_THREADS=4 FLAGS_cpu_deterministic=1
OVERRIDES=(Global.save_model_dir=output/ota_rec Global.pretrained_model=pretrain/arabic_PP-OCRv5_mobile_rec_pretrained
  Global.character_dict_path=data/dict.txt Train.dataset.data_dir=data/ 'Train.dataset.label_file_list=[data/train_list.txt]'
  Eval.dataset.data_dir=data/ 'Eval.dataset.label_file_list=[data/val_list.txt]' Global.seed=2025)
[ -f output/ota_rec/latest.pdparams ] && OVERRIDES+=(Global.checkpoints=output/ota_rec/latest)
for arg in "$@"; do
  [ "$arg" = "-o" ] || OVERRIDES+=("$arg")
done
exec nice -n 10 venv/bin/python PaddleOCR/tools/train.py -c ota_rec_finetune.yml -o "${OVERRIDES[@]}"
