#!/bin/bash
# Resumable CPU fine-tune on the developer machine (never part of the app).
# Run from a work folder that holds: venv/ (paddlepaddle 3.3.1), PaddleOCR/
# (tag v3.3.0, c2b0390d), pretrain/arabic_PP-OCRv5_mobile_rec_pretrained.pdparams,
# data/ (make_rec_dataset.py output) and ota_rec_finetune.yml.
# Four threads at most; PaddleOCR writes output/ota_rec/latest every epoch and
# best_accuracy at every evaluation, and a rerun resumes from latest.
set -o pipefail
cd "$(dirname "$0")"
export OMP_NUM_THREADS=4 MKL_NUM_THREADS=4 OPENBLAS_NUM_THREADS=4 FLAGS_cpu_deterministic=1
RESUME=()
[ -f output/ota_rec/latest.pdparams ] && RESUME=(-o Global.checkpoints=output/ota_rec/latest)
exec nice -n 10 venv/bin/python PaddleOCR/tools/train.py -c ota_rec_finetune.yml \
  -o Global.save_model_dir=output/ota_rec Global.pretrained_model=pretrain/arabic_PP-OCRv5_mobile_rec_pretrained \
     Global.character_dict_path=data/dict.txt Train.dataset.data_dir=data/ 'Train.dataset.label_file_list=[data/train_list.txt]' \
     Eval.dataset.data_dir=data/ 'Eval.dataset.label_file_list=[data/val_list.txt]' Global.seed=2025 "$@" "${RESUME[@]}"
