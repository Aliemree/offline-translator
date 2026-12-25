# Üçüncü taraf bileşenler ve lisanslar

Bu belge uygulamadaki Ayarlar > Hakkında > **Lisanslar** ekranıyla aynı envanteri verir. Kaynak: `app/src/main/assets/licenses/index.json`; lisansların tam metni aynı klasördeki `.txt` dosyalarındadır.

Kural: her lisans bileşenin kendi kaynağından (LICENSE dosyası, yayımlanmış POM, crate Cargo.toml, model kartı) okunur. Okunamayan bileşen gizlenmez; "Lisans doğrulanamadı" yazılır ve `docs/DECISIONS.md` içinde `Lisans doğrulanamadı: <id>` satırı taşır.

Yeniden üretim:

- Gradle çalışma zamanı artefaktları: `tools/licenses/runtime-artifacts.sh` → `app/src/test/resources/licenses/expected-artifacts.txt` (`LicenseIndexTest` her artefaktın bir satıra bağlı olduğunu denetler).
- Rust crate listesi: `tools/licenses/rust-crates.py` → `app/src/main/assets/licenses/rust-crates.txt`.

| Bileşen | Lisans | Doğrulandı | Kaynak | Not |
|---|---|---|---|---|
| OkumaHane (offline-translator çatalı) | GPL-3.0-or-later | evet | https://github.com/DavidVentura/offline-translator | Uygulamanın kendisi. Upstream offline-translator (David V) GPL-3.0 lisanslıdır; çatal aynı lisansla dağıtılır ve upstream telif başlıkları korunur. |
| translator-rs (çeviri, OCR, PDF ve ses motoru) | MIT | evet | https://github.com/DavidVentura/translator-rs | Yerel kütüphanenin çekirdeği. Lisans deposundaki LICENSE dosyasından okundu (commit 3f0c4d1). |
| MuPDF ve mupdf-rs | AGPL-3.0 | evet | https://github.com/DavidVentura/mupdf-rs | PDF açma ve sayfa çizme. GPL-3.0 uygulamayla birlikte dağıtım AGPL-3.0 koşullarını getirir: tam kaynak kodu açık depodadır. AGPL ağ üzerinden kullanımı da kapsar; uygulamanın yerel HTTP sunucusu (Gelişmiş, varsayılan kapalı) açılırsa bu koşul geçerlidir. |
| MuPDF içindeki kütüphaneler (FreeType, HarfBuzz, jbig2dec, lcms2, libjpeg, OpenJPEG, zlib, Brotli, Gumbo, extract, MuJS) | FTL, MIT, AGPL-3.0, BSD-2-Clause, IJG, Zlib, Apache-2.0, ISC (kütüphane başına) | evet | https://github.com/DavidVentura/mupdf-rs/tree/main/mupdf-sys | Her kütüphanenin lisans dosyası MuPDF kaynak ağacından aynen alındı. |
| slimt (çeviri çıkarımı) | GPL-2.0 | evet | https://github.com/jerinphilip/slimt | Lisans dosyası GPL-2.0 metnidir ve kaynakta sürüm seçimi ('veya sonraki sürüm') yazılı değildir. GPL-2.0 madde 9'a göre sürüm belirtilmemişse herhangi bir GPL sürümü seçilebilir; uygulama GPL-3.0 seçer. İçindeki ruy ve sentencepiece Apache-2.0 lisanslıdır. |
| MNN (sinir ağı çıkarımı) | Apache-2.0 | evet | https://github.com/alibaba/MNN | Lisans mnn-sys deposundaki 3rd_party/MNN/LICENSE.txt dosyasından okundu. |
| eSpeak NG ve dil sözlükleri | GPL-3.0-or-later | evet | https://github.com/espeak-ng/espeak-ng | Seslendirmede okunuş üretir. Ana lisans COPYING (GPL-3.0); bazı yardımcı dosyalar BSD-2-Clause, Apache-2.0 ve Unicode lisanslıdır. Dil sözlükleri (tts-espeak-dict-*) eSpeak NG'nin parçasıdır. |
| piper-rs ve espeak-rs | MIT | evet | https://github.com/DavidVentura/piper-rs | Lisans Cargo.toml ve crates/espeak-rs/LICENSE dosyasından okundu. |
| CLD2 (dil algılama) | Apache-2.0 | evet | https://github.com/DavidVentura/rust-cld2 | C++ kütüphanesi Apache-2.0 (cld2-sys/cld2/LICENSE); Rust sarmalayıcısı Unlicense veya Apache-2.0. |
| mucab (Japonca sözcük bölücü kodu) | MIT | evet | https://github.com/DavidVentura/mucab | Depoda LICENSE dosyası yok; lisans yazarın Cargo.toml dosyasında MIT olarak yazılı. |
| Tarkka (sözlük dosyası okuyucu) | Lisans doğrulanamadı | **hayır** | https://github.com/DavidVentura/tarkka | Kaynak deposunda lisans dosyası ve Cargo.toml lisans alanı yok. Kullanıcıya soruldu. |
| adblock-rust (reklam engelleme motoru) | MPL-2.0 | evet | https://github.com/brave/adblock-rust | Yalnız uygulama içi tarayıcıda kullanılır. Lisans crate bildiriminden okundu. |
| UniFFI (Kotlin–Rust köprüsü) | MPL-2.0 | evet | https://github.com/mozilla/uniffi-rs | Lisans crate bildiriminden okundu. |
| ICU4X (Unicode veri ve kuralları) | Unicode-3.0 | evet | https://github.com/unicode-org/icu4x | icu_* ve ilgili crate'ler. Metin icu_properties crate'inin LICENSE dosyasıdır. |
| lopdf (PDF yazma) | MIT | evet | https://github.com/J-F-Liu/lopdf | Tarayıcının PDF üretimi. Lisans deposundaki LICENSE dosyasından okundu. |
| fax (CCITT G4 sıkıştırma) | MIT | evet | https://github.com/pdf-rs/fax | Tarayıcının siyah-beyaz PDF sıkıştırması. Lisans crate LICENSE dosyasından okundu. |
| fst (sözcük listesi dizini) | Unlicense OR MIT | evet | https://github.com/BurntSushi/fst | Sözcük listesi ve sözlük paketlerinin dizini. Lisans crate COPYING dosyasından okundu. |
| Diğer Rust kütüphaneleri (crate listesi) | MIT, Apache-2.0, BSD, Zlib, ISC, Unlicense (crate başına) | evet | https://crates.io | Yerel kütüphaneye bağlanan tüm crate'ler ve kendi Cargo.toml lisans alanları. Liste cargo metadata ile üretildi. |
| AndroidX ve Jetpack Compose (Room, CameraX, Media3, Navigation, Lifecycle, DataStore …) | Apache-2.0 | evet | https://android.googlesource.com/platform/frameworks/support | Lisans her kütüphanenin yayımlanmış POM dosyasından okundu. CameraX camera-core libyuv içerir (ayrı satır). |
| libyuv (CameraX içinde) | BSD-3-Clause | evet | https://chromium.googlesource.com/libyuv/libyuv | camera-core POM dosyası libyuv için BSD lisansını gösterir; metin libyuv deposundaki LICENSE dosyasıdır. |
| Kotlin standart kütüphanesi, kotlinx.coroutines, kotlinx.serialization | Apache-2.0 | evet | https://github.com/JetBrains/kotlin | Lisans POM dosyalarından okundu. |
| Material Components for Android | Apache-2.0 | evet | https://github.com/material-components/material-components-android | Lisans POM dosyasından okundu. |
| Guava, Error Prone ve AutoValue ek açıklamaları, JSpecify | Apache-2.0 | evet | https://github.com/google/guava | Media3 ve CameraX ile gelir. Lisans POM dosyalarından (Guava ve AutoValue için üst POM) okundu. |
| uCrop (görüntü kırpma) | Apache-2.0 | evet | https://github.com/Yalantis/uCrop | Lisans POM dosyasından okundu. |
| JNA (Java Native Access) | LGPL-2.1-or-later OR Apache-2.0 | evet | https://github.com/java-native-access/jna | İki lisanslıdır; uygulama Apache-2.0 seçeneğini kullanır. Lisans POM dosyasından okundu. |
| Firefox çeviri modelleri (Mozilla) | MPL-2.0 | evet | https://github.com/mozilla/firefox-translations-models | Çeviri paketleri. Uygulamaya gömülü değildir; kullanıcı dil paketini indirirse gelir. |
| PaddleOCR PP-OCRv5 modelleri | Apache-2.0 | evet | https://github.com/PaddlePaddle/PaddleOCR | Metin algılayıcı ve yazı tanıyıcılar (Latin, Arapça dahil; Osmanlıca okuma Arapça v5'i kullanır). Kullanıcı OCR paketini indirirse gelir. |
| Upstream'in eğittiği OCR modelleri (PP-OCRv6, Gürcüce, İbranice, Hint, mürekkep) | Lisans doğrulanamadı | **hayır** | https://github.com/DavidVentura/offline-translator | Lisans ve eğitim verisi yazılı değil. Kullanıcıya soruldu. |
| Türkçe ses tr_TR-dfki-medium (Piper) | CC-BY-NC-SA-4.0 | evet | https://huggingface.co/rhasspy/piper-voices/tree/main/tr/tr_TR/dfki/medium | Kişisel, ticari olmayan kullanım; aynı lisansla paylaşım. Uygulamaya gömülü değildir; kullanıcı indirir. Atıf: dfki-ot-data, MaryTTS. |
| MMS ses modelleri (Meta) | CC-BY-NC-4.0 | evet | https://huggingface.co/facebook/mms-tts | Bazı dillerin sesleri; ONNX dönüşümü willwade/mms-tts-multilingual-models-onnx (aynı lisans). Ticari olmayan kullanım. |
| Kokoro-82M ses modeli | Apache-2.0 | evet | https://huggingface.co/hexgrad/Kokoro-82M | ONNX dosyaları kokoro-onnx sürümünden gelir. Kullanıcı indirirse gelir. |
| Diğer dillerin ses modelleri (Piper, Coqui, Cotovia, Mimic 3, Glow-TTS, Sherpa) | Lisans doğrulanamadı (ses başına farklı) | **hayır** | https://huggingface.co/rhasspy/piper-voices | Her sesin lisansı kendi model kartındadır; model kartları tek tek okunmadı. Kullanıcıya soruldu. |
| Sözlükler (Vikisözlük, Kaikki aracılığıyla) | CC-BY-SA-4.0 ve GFDL | evet | https://kaikki.org | Sözlük paketleri Vikisözlük maddelerinden üretilir. Vikisözlük metinleri CC BY-SA 4.0 ve GFDL altındadır (Wiktionary:Copyrights). Kullanıcı indirirse gelir. |
| Japonca okuma verisi (mucab.bin) | Lisans doğrulanamadı | **hayır** | https://github.com/DavidVentura/mucab | IPADIC mi UniDic mi kullanıldığı yazılı değil. Kullanıcıya soruldu. |
| DocAligner belge kenarı model ağırlıkları | Lisans doğrulanamadı | **hayır** | https://github.com/DocsaidLab/DocAligner | Kod Apache-2.0; ağırlıkların lisansı ve eğitim verisi yazılı değil. Uygulama bu paketi önermez. |
| Reklam engelleme listeleri (EasyList, EasyPrivacy, Fanboy, uBlock, AdGuard) | GPL-3.0-or-later (EasyList ayrıca CC-BY-SA-3.0) | evet | https://easylist.to/pages/licence.html | Yalnız uygulama içi tarayıcıda, indirilirse. EasyList listeleri GPL-3.0+ veya CC BY-SA 3.0+; uBlock uAssets ve AdGuard filtreleri GPL-3.0. Atıf: The EasyList authors (https://easylist.to/). |
| hunspell-tr (Türkçe el yazısı sözcük listesi kaynağı) | MPL-2.0 | evet | https://github.com/tdd-ai/hunspell-tr | Depodaki LICENSE dosyası MPL-2.0'dır (MIT değil). Sözcük listesi paketi yayın bekliyor. |
| Osmanlıca sözlük paketi ota_lex_v1 (Vikisözlük) | CC-BY-SA-4.0 | evet | https://dumps.wikimedia.org/trwiktionary/20261201/ | Vikisözlük katkıcıları, 'Osmanlı Türkçesi' maddeleri, tr.wiktionary.org, 1 Aralık 2026 dökümü, CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/). Değiştirilerek kullanılmıştır. Paket yayın bekliyor. |

## Henüz envantere girmeyenler

Şu Osmanlıca bileşenler henüz uygulamada ya da yayında değildir; geldiklerinde DECISIONS'taki Osmanlıca lisans bileşen listesinden bu envantere eklenir: `ota-rec` tanıyıcı ve eğitim verisi, Rika paketi, Osmanlıca yazı tipi, `langid.bin`. Redhouse 1890, Kâmûs-ı Türkî ve Lehçe-i Osmânî v1 sözlük paketine girmedi; Ottoman2Turkish ve LATOC metni pakete girmez (DECISIONS 2026-12-24 ve 2026-12-25 kayıtları).
