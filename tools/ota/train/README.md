# Osmanlıca satır tanıyıcı ince ayarı (`ota_rec_v1`)

Geliştirici makinesi aracıdır; uygulamaya, APK'ya ya da CI'a girmez. Üçüncü taraf eğitim
kodu (PaddleOCR) yalnız iş klasöründe çalışır.

## Bileşenler

| Dosya | Görev |
|---|---|
| `make_rec_dataset.py` | PaddleOCR `rec` eğitim seti; lisans, değerlendirme seti ve karakter kümesi denetimi |
| `test_make_rec_dataset.py` | `make_rec_dataset.py` testleri |
| `arabic_PP-OCRv5_keys.txt` | upstream sınıf listesi (PaddleOCR `ppocrv5_arabic_dict.txt` ile bayt bayt aynı, Apache-2.0) |
| `ota_rec_finetune.yml` | PaddleOCR v3.3.0 `arabic_PP-OCRv5_mobile_rec.yaml` tabanlı CPU ince ayar yapılandırması |
| `train.sh` | 4 iş parçacıklı, kaldığı yerden süren eğitim; tüm `-o` ayarları tek listede birleşir |
| `convert.sh` | Paddle çıkarım modeli → ONNX (opset 14) → MNN int8 ağırlık |
| `MODEL_CARD.md.tmpl` | paket model kartı şablonu |

`train.sh`, `convert.sh` ve `ota_rec_finetune.yml` depo dışındaki bir iş klasörüne kopyalanıp
orada çalıştırılır. İki betik kendi klasörüne geçer ve `venv/bin` kullanır; depo içinde
çalıştırılırsa durur. Ağırlıklar, `data/` ve `export/` depoya girmez.

## Sabit sürümler

- PaddleOCR `v3.3.0` (`c2b0390d9a89ee76148be5c9d758a028527214d4`), Apache-2.0.
- Python 3.12 (uv), paddlepaddle 3.3.1, paddle2onnx 2.1.0, MNN 3.6.2 (`mnnconvert`).
- Taban ağırlık: `arabic_PP-OCRv5_mobile_rec_pretrained.pdparams`
  (SHA-256 `67bfef7d6304fc05ad5846c65e2e4e2587218a2b1de1c46989d7abc1a7a2d855`).
- Taban çıkarım modeli (dönüşüm sınaması): `arabic_PP-OCRv5_mobile_rec_infer.tar`
  (SHA-256 `a25c1f96cd0cda485b942851b5afb4a95bc4041a56c295bb4439190d53ee0a14`).

## Komutlar

```sh
# 1. Testler
python -m pytest tools/ota/train -q

# 2. Set (Wikisource kamu malı metinleri, üç OFL yazı tipi)
python tools/ota/train/make_rec_dataset.py --synthetic 30000 --texts ws_pd_texts.txt \
  --font eval-data/ota/fonts/Amiri-Regular.ttf --font eval-data/ota/fonts/NotoNaskhArabic-wght.ttf \
  --font eval-data/ota/fonts/ScheherazadeNew-Regular.ttf \
  --forbid-images <S2 Akis satır klasörü> --out <iş>/data --manifest <iş>/data/data_manifest.json --seed 2025

# S3 ve S1 dışlaması varsayılandır (eval-data/ota/s3/manifest.json, tools/eval/ota/texts_pd_ota.txt).
# Manifestteki her S3 doğru metin dosyası yerelde ve aynı SHA-256 ile bulunmalıdır; yoksa set kurulmaz.
# Etiketlerde ي/ى → ی, ك → ک (ota::normalize::key_form kuralı).

# 3. Eğitim (iş klasöründe)
./train.sh -o Global.epoch_num=1 'Global.eval_batch_step=[0,200]'

# 4. Dışa aktarım ve dönüşüm
venv/bin/python PaddleOCR/tools/export_model.py -c ota_rec_finetune.yml \
  -o Global.pretrained_model=output/ota_rec/best_accuracy Global.character_dict_path=data/dict.txt \
     Global.save_inference_dir=export/step200
./convert.sh export/step200 export/step200_int8.mnn

# 5. Ölçüm: modeller klasöründe tanıyıcı dosyası aynı adla değiştirilir
ota_eval --set eval-data/ota/s3 --mode ocr --engine baseline-ar --models <klasör> --label public-domain --out s3.json
ota_eval --set <S2 Akis> --mode e2e --engine arabic-v5 --models <klasör> --lex <ota_lex_v1> --label apache-2.0 --out s2.json
```

`ws_pd_texts.txt`: Wikisource (wikisource.org) Osmanlıca sayfalarından seçilen 65 sayfa
(108 225 karakter). Kural: yazarı 1955 ya da önce ölmüş (Türkiye'de ölüm + 70 yıl), resmî
metin (FSEK md. 31: kanun, muahede, nizamname, beyanname), anonim halk metni ya da `PD-old`.
Tevfik Fikret sayfaları çıkarıldı (Rübâb-ı Şikeste bir S3 eseridir); Kürtçe, kişi ve yardım
sayfaları çıkarıldı. Yazarı doğrulanamayan 63 sayfa girmedi. Dosya ve seçim listesi depoya girmez.
Wikisource aktarımları sitede CC BY-SA 4.0 ile sunulur; dosyadaki `public-domain` etiketi
yukarıdaki kurala göre elle verilmiştir ve `make_rec_dataset.py` bu etiketi denetlemez.
Gerekçe ve dağıtım koşulu model kartında (`MODEL_CARD.md.tmpl`) yazılıdır.

Etiketler görsel sıradadır (şeritte soldan sağa; Latin ve rakam koşuları kendi sırasında);
taban model de bu sırayı verir, çalışma zamanı geri çevirir. Eğitim sözlüğü `dict.txt` adını
taşır: yolunda "arabic" geçerse PaddleOCR kendi değerlendirmesinde metni bir kez daha çevirir.

## Makine ve süre (2026-12-25)

Mac (Apple Silicon, 8 çekirdek, 16 GB; iki başka iş kolu ve emülatörlerle paylaşıldı).
paddlepaddle macOS arm64 CPU yapısı fiilen tek çekirdek kullandı; eğitim süreci 6,5 GB RSS.

- Set: 30 000 satır, 49 s.
- Eğitim: 200 adım × 32 satır (6 400 satır, setin %22'si), 13,6–30 s/adım, 64 dakika; durduruldu.
- Dışa aktarım + dönüşüm: 1 dakikadan az.

## Dönüşüm sınaması

Taban ağırlık bu yapılandırmayla dışa aktarılıp `convert.sh` ile dönüştürüldü: S3'te CER
uygulamadaki modelle aynı (0,1605 / şerit yolu 0,1678). Dosya özeti farklı (sürüm baytları),
çıktı aynı.

Süreler paylaşılan makinede ölçüldü (iki iş kolu ve üç emülatör). 200 adımlık modelin S3
ölçümünde sayfa süresi 447 → 1 169 ms (arabic-v5) ve 237 → 777 ms (baseline-ar) çıktı; mimari
aynı, MNN boyutu neredeyse aynıdır (2 178 128 / uygulamadaki 2 178 136 bayt). Bu sayılar süre kanıtı değildir; paket kararından önce
süre boş makinede ya da cihazda yeniden ölçülür.
