# Osmanlıca modülü: tasarım

Durum: taslak, kullanıcı onayı bekliyor (2026-12-24). Builder check sonrası güncellendi; kararlar bölüm 19'da. Kısa ad: **OS** kilometre taşı.
Kaynaklar: `docs/BACKLOG-osmanlica-elyazisi-tarama.md` (§1, §4–§10), Osmanlıca teknoloji araştırma notu (2026-12-23, ajan çalışma alanı), tarama ve el yazısı tasarımı (`2026-12-23-scanner-handwriting-design.md`) ve planı, kaynak kod (develop, a8dabab).

Bağlayıcı kullanıcı kararları:
1. Çevrimdışı önce gelir. Ücretsiz ve açık kaynak. Ücretli API yok.
2. Osmanlıca → günümüz Türkçesi: çevrimdışı sözlük + sadeleştirme. Kendi küçük modelimiz daha sonra gelir.
3. Osmanlıca el yazısı: yalnız Rika. Deneysel. Kullanıcı açarsa çalışır.
4. Paketler fork'un GitHub Release sayfasında durur. İlk yüklemeden önce kullanıcıya sorulur.
5. OCR/HTR ölçümü yalnız sentetik veya kamu malı veriyle yapılır. Kişisel belge asla kullanılmaz.
6. Sıra: Tarama + el yazısı (sürüyor) → Osmanlıca → M5–M7.
7. Her özellik gerçek kullanıcı gibi denenir. Ekran görüntüleri `~/OkumaHane-ekranlar/` altına. CER/WER dürüst raporlanır.
8. Kilometre taşı sonunda tek push.

M5–M7'ye ait olanlar burada yapılmaz: AIDL kapatma, upstream eklerini Ayarlar > Gelişmiş altına alma, açılış ekranı (kitaplık + Devam + hızlı eylemler), içindekiler/bölüm gezintisi. Bu tasarım onlara yalnız ek yer bırakır (bölüm "M5–M7 ilişkisi").

---

## 1. Amaç

Kullanıcı Osmanlıca bir kitabı, PDF'i veya kâğıt sayfayı açar. Uygulama metni üç ayrı katmanda gösterir:
- **Orijinal**: Arap harfli Osmanlıca metin, sağdan sola.
- **Latin harfli**: aynı metnin harf harf aktarımı.
- **Günümüz Türkçesi**: eski kelimelerin bugünkü karşılıkları ile sadeleştirilmiş taslak.

Her katman ayrı görünür. Kullanıcı istediği katmanı seçer. Günümüz Türkçesi Türkçe sesle okunur. Okunan cümle sayfada vurgulanır.

Neden: Osmanlıca metin bugün çoğu okur için kapalıdır. Çevrimiçi araçlar belgeyi sunucuya gönderir veya ücretlidir. Uygulama bunu cihazda, ücretsiz ve dürüst biçimde yapmalıdır.

## 2. Hedefler

1. Dil kodu `ota` (yazı `Arab`). Kitaplıkta "Osmanlıca" adıyla görünür.
2. Otomatik algılama: Osmanlıca metni Arapça, Farsça ve Urduca metinden ayırır. Kullanıcı her zaman elle değiştirebilir.
3. Dijital (metin katmanlı) Osmanlıca PDF okuma: sunum biçimi harfleri katlanır, metin kalite kapısından geçer. Kapıyı geçemeyen sayfa OCR'a gider.
4. Taranmış matbu Osmanlıca (Nesih) OCR: önce mevcut Arapça tanıyıcı, ölçümde daha iyi çıkarsa ince ayarlı Osmanlıca paket.
5. Latin harfe aktarım: sözlük + ek çözümleme + kurallar. Belirsiz kelimede seçenekler görünür.
6. Günümüz Türkçesi: kelime sadeleştirme taslağı. Kelimeye dokununca anlam kartı açılır.
7. Kelime düzeyinde güven işareti. Her katmanda kullanıcı düzeltmesi. Düzeltmeler yalnız cihazda kalır.
8. Kamera ve galeri girişi: mevcut tarayıcı oturumu kullanılır. Hibrit PDF'in görünmez katmanında orijinal metin durur.
9. Seslendirme: Günümüz Türkçesi (veya Latin harfli) katman Türkçe sesle okunur. Cümle vurgusu orijinal sayfada da çalışır.
10. Rika el yazısı: deneysel, isteğe bağlı, her satır "kontrol et" işaretli.
11. Telefon ve tablet; dikey ve yatay; RTL içerik doğru görünür.

## 3. Hedef dışı

- Divani, Talik ve Siyakat tanıma. Açık veri ve model yok. Arayüz bunu açıkça söyler.
- Nesih el yazması (yazma eser) tanıma. 3B üstü model gerekir; 4 GB cihazda olmaz.
- Cihazda büyük dil modeli ile akıcı çeviri (0,8B–4B). Bellek ve uydurma riski yüksek.
- Çevrimiçi Osmanlıca hizmeti. Bu modül ağ çağrısı eklemez (yalnız paket indirme).
- Akademik transkripsiyon (İA/IJMES: ḳ ḥ ṣ ʿ ā). v1 sade Latin üretir. Sözlük akademik biçimi de saklar; mod ileride açılabilir.
- Canlı kamera üstü Osmanlıca çeviri. Yalnız tarayıcı (çek → işle → oku).
- Arapça ayet ve Farsça beyitlerin aktarımı veya çevirisi. İşaretlenir, orijinal gösterilir.
- Cihazda model eğitimi.
- Kendi küçük sadeleştirme modelimiz (Marian tiny). Ayrı karar ve ayrı tasarım; bu taşta yalnız ek yeri vardır.

## 4. Anti-hedefler

- Güvenilmez tanımayı güvenilir gibi sunmak. Otomatik metnin yanında her zaman "otomatik, hata olabilir" notu ve işaret sayısı durur.
- Üç aşamayı tek çıktıda karıştırmak. OCR, aktarım ve sadeleştirme ayrı katmandır. Her biri ayrı görünür, ayrı düzeltilir.
- Günümüz Türkçesi katmanını orijinale ulaşılamayan biçimde göstermek. Orijinal her zaman tek dokunuşla görünür.
- Sözlükte olmayan kelimeye uydurma anlam yazmak. Anlam yoksa "sözlükte yok" yazar.
- Düşük güvenli kelimeyi sessizce atmak.
- NC (ticari olmayan) veya lisanssız veriyle eğitilmiş ağırlık göndermek.
- Kişisel belgeyi ölçüm setine, depoya veya ağa koymak.
- 4 GB cihazda bellek taşması; arayüz donması; iptal edilemeyen iş.
- Çalışan Türkçe/İngilizce okuma, çeviri, tarama ve anlatım yollarını bozmak veya yeniden yazmak.

## 5. Kısıtlar

- `minSdk 23`, `targetSdk 36`. Hedef cihaz Galaxy Tab A9 (Helio G99, 4 GB). Telefonlar da desteklenir.
- Yeni çıkarım motoru yok. Mevcut MNN (PP-OCR), MuPDF, `fst` (tarama planındaki sözcük listesi) kullanılır. Rika deneyi için MNN-LLM gerekir; uygunluğu O6'da ayrıca ölçülür.
- Rust değişikliği yalnız `app/src/main/bindings` içinde. translator-rs fork'lanmaz.
- Upstream katalog (`index_v7.json`, upstream sunucusundan güncellenir) değiştirilmez. `ota` ve Osmanlıca paketleri uygulamaya ait listede durur. Tarama planındaki "OkumaHane paketleri" deseni kullanılır (`TurkishWordListPack`).
- APK büyümesi: ABI başına ≤ 150 KB (Rust motoru + kurallar + algılama ipuçları + arayüz). Sözlük ve modeller pakettir.
- Paket bütünlüğü: her paket tek zip dosyasıdır. Zip, `pack_digests.json` içinde URL + boyut + SHA-256 ile doğrulanır (mevcut `PackDigests`). Zip içindeki her dosyanın özeti `manifest.json`'da durur ve açıldıktan sonra denetlenir (bölüm 19.6).
- Tek ağır iş kuyruğu (`HeavyWorkQueue`) ve tek TTS yuvası kuralı korunur.
- Room şeması bugün v3 (tarama). Osmanlıca tek bir elle göç ekler. Sürüm numarası birleştirme anındaki sıradaki numaradır (bölüm 19.8).

## 6. Kod gerçekleri (develop)

Not: "Planlandı" diye işaretli satırlar develop'ta henüz yoktur. Tarama planının görevleridir (bölüm 19.7).

| Alan | Durum | Sonuç |
|---|---|---|
| Arapça OCR paketi | `index_v7.json`: `ocr-ppocr-arabic` = `arabic_PP-OCRv5_mobile_rec_infer_int8.mnn` (2.178.136 B) + `arabic_PP-OCRv5_keys.txt` (2.369 B). `ar` ve `fa` bu pakete bağlı. Anahtar kümesi ڭ, پ, چ, ژ, گ, ۋ dahil tüm Osmanlıca harfleri kapsar (araştırma notu). | Yeni karakter kümesi gerekmez. İnce ayarlı model aynı anahtar dosyasıyla çalışır. |
| OCR girişi | `book_ocr.rs::ocr_page_lines(…, language_code)` dili `recognizer_script_for_language` ile katalogdan çözer. `latin_v5_engine` katalog dışı model yolu ile motor kurar. | `ota` katalogda yok. Osmanlıca için `latin_v5_engine` benzeri bir `ota_engine(models)` kurulur (`PpocrScript::Arabic`). |
| Harf güveni | **Planlandı.** Tarama planı (Task 14): `detect_only_image` + `dewarp_strips` + `recognize_strip_firings` → `StripChar { ch, score, at }`. Satır kapısı yok. | Osmanlıca tanıyıcı bu yolu kullanır: kelime güveni elde edilir. |
| PDF metni | `book_extract.rs`: `PRESERVE_LIGATURES | PRESERVE_WHITESPACE | ACCURATE_BBOXES | PRESERVE_IMAGES`. Arapça katlama yok. MuPDF 1.28 RTL koşularını mantıksal sıraya çevirir (araştırma, kaynak satırı). | Katlama ve kalite kapısı Kotlin metin hattında eklenir. |
| Metin temizleme | `TextNormalizer`: `java.text.Bidi` ile mantıksal sıra, RTL kümelerde eksik boşluk sezgisi, `expandLigatures` (harf kenarlarını korur). | Lam-elif ve sunum biçimi katlaması aynı kenar koruma kuralıyla eklenir. |
| Dil kodu | `LanguageCodes.canonical/toCatalog`: katalog biçimi. | `ota` olduğu gibi geçer. Uygulamaya ait dil kümesi katalog kümesine eklenir. |
| Kitap dili | `BookLanguageResolver(detect, catalog)`: ön ve gövde sayfaları oylar. CLD2 Osmanlıcayı bilmez (fa/ar/ur der). | `detect` sarmalanır: Arap harfli sonuçta Osmanlıca sınıflandırıcı çalışır. |
| Panel | `TranslationPane`: özgün metin `TextDirection.Content` ile, çeviri `TextDirection.Ltr` ile çizilir. `ViewMode { ORIGINAL, PANE, BOTH }`. | RTL içerik zaten doğru yönde. Panele katman seçici eklenir. |
| Anlatım | `NarrationSourceResolver.resolve(language, readMode)`: `ReadMode { TRANSLATION, ORIGINAL }`. Türkçe değilse ve çeviri açıksa Türkçeye çevirip okur. `NarrationItem.spans` kaynak cümlenin kutularıdır. | `ota` için yeni dal: metin Osmanlıca katmanlarından gelir, ses `tr`. Vurgu kaynak cümlenin kutularını kullanır. |
| Katalog | Uygulama katalogu `offline-translator.davidv.dev/index_v7.json`'dan günceller. `PackDigests` (develop'ta var): `assets/pack_digests.json`, URL ile anahtarlı, boyut + SHA-256. `PackInstaller` zip açar ve dışarı kaçan girdiyi reddeder. | Osmanlıca paketleri uygulamaya ait listede, fork Release'te, özet tablosunda. |
| Room v3 | `books(origin, originMeta, textRevision)`, `book_settings(sourceLanguage, translate, viewMode, voiceName, speechSpeed, readMode)`, `page_texts`, `segment_translations(…, pair, modelVersion)`, `scan_sessions`, `scan_pages`, `user_words`, `corrections`. | Sıradaki sürüm: Osmanlıca düzeltme ve kullanıcı sözlüğü tabloları, `book_settings.otaLayer` ve `trustTextLayer`. |
| Tarayıcı | **Planlandı** (tarama Task 12, 13, 18). `PageRecognizer { id, version, availability(), recognize() }`; `RecognizedPage` satırlarında `direction` (LTR/RTL) ve `script`; görünmez katmanda RTL kelime görsel sırayla yazılır, T2'de Arapça gidiş-dönüş testi var. | Osmanlıca üçüncü tanıyıcı olarak takılır. Hat, depolama ve PDF yazıcı değişmez. |

translator-rs `3f0c4d1` durumu: `dewarp_strips`, `recognize_strip_firings` ve `detect_only_image` public. `bidi_reorder_rtl_line` private (`translator-core/src/ocr.rs:625`). `reverse_visual_to_logical` `pub(crate)` (`ppocr.rs:1450`). Upstream RTL satırda harf konumlarını atar (`ppocr.rs:1368–1378`). Bu yüzden mantıksal sıra ve kelime kutusu bindings içinde yazılır (bölüm 19.7).

Doğrulanacak: algılayıcının `unclip` oranı dışarıdan ayarlanabilir mi; mevcut MNN derlemesinde LLM modülü var mı. Her biri ilgili aşamanın ilk adımıdır.

## 7. Yaklaşımlar

### A. Seçilen: mevcut yığın + bindings'te deterministik Osmanlıca motoru
- OCR: mevcut PP-OCR (Arapça v5), sonra aynı mimaride ince ayarlı Osmanlıca paket.
- Aktarım: Rust'ta sözlük + ek çözümleme + harf kuralları. Mikro saniye düzeyinde. Aynı girdi her zaman aynı çıktıyı verir.
- Sadeleştirme: sözlükten kelime karşılıkları ve anlam kartı. Uydurma yok.
- Neden: 4 GB'ta rahat çalışır. APK büyümez. Lisans temiz. Her katman ölçülebilir ve açıklanabilir. Hata nerede olursa olsun kullanıcı orijinale döner.
- Bedel: Günümüz Türkçesi akıcı değildir. Sözdizimi aynı kalır. Bu yüzden "taslak" etiketi taşır.

### B. Elendi: tek büyük görü-dil modeli (sayfa → Latin → Türkçe)
Ottoman-Print-OCR-Qwen4B ve Ota-Translate-Qwen3.5-4B: 4B, int4'te ≈ 2,6 GB, 4 GB cihazda bellek taşar. Lisans CC-BY-NC-4.0. Aşamalar ayrı görünmez. Uydurma riski yüksek.

### C. Elendi: Tesseract `ara`/`fas`
`ota` traineddata yok. Ölçülen karakter doğruluğu ≈ %75–77 (CER ≈ %23–25). İkinci OCR yığını ve yeni yerel kütüphane ekler.

### D. Ertelendi: küçük seq2seq aktarım/sadeleştirme (Marian tiny, slimt)
Mevcut Bergamot/slimt çalışma zamanında çalışabilir (≈ 15–20 MB). Paralel veri yok. Kullanıcı kararı: önce sözlük, kendi küçük model sonra. Ek yeri: `segment_translations` (`pair = "ota_latn>tr"`).

## 8. Mimari

```
Giriş ─┬─ Dijital PDF ──► MuPDF metni ─► Arapça katlama ─► Kalite kapısı ──┐
       ├─ Taranmış PDF ─► sayfa görüntüsü ─────────────────────────────────┤
       └─ Kamera/galeri ► Tarayıcı oturumu (mevcut hat) ─► işlenmiş sayfa ─┤
                                                                           ▼
                                 Osmanlıca tanıyıcı (PP-OCR Arapça/ota, şerit yolu, harf güveni)
                                                                           ▼
                         Katman 1: ORİJİNAL (PageText, mantıksal sıra, kelime güveni)
                                                                           ▼
                     Belirteçleme + anahtar normalleştirme (kef/ye, hareke, tatvil, ZWNJ)
                                                                           ▼
                Katman 2: LATİN HARFLİ (sözlük → ek çözümleme → harf kuralı; seçenekler)
                                                                           ▼
          Katman 3: GÜNÜMÜZ TÜRKÇESİ (sadeleştirme sözlüğü; anlam kartı; "taslak")
                                                                           ▼
             Panel (katman seçici) · Alt alta görünüm · Anlatım (tr ses) · Vurgu
```

Kotlin paketi `dev.davidv.translator.library.ottoman`. Rust modülü `bindings/src/ota/`: `normalize.rs`, `detect.rs`, `ocr.rs`, `lexicon.rs`, `translit.rs`, `simplify.rs`. Cargo özelliği `ota` (varsayılan açık).

Katman 2 ve 3 deterministiktir ve hızlıdır (sayfa başı < 20 ms, tahmin). Bu yüzden önbelleğe yazılmaz. Sayfa metni + paket sürümü + kullanıcı düzeltmeleri her seferinde aynı sonucu verir. Bellekte sayfa başı LRU önbellek tutulur. Kalıcı olan yalnız kullanıcı düzeltmeleridir.

### 8.1 Dil kodu ve algılama
- `ota` uygulamaya ait dil listesindedir (`AppLanguages.OTTOMAN = "ota"`, ad "Osmanlıca", yazı `Arab`). `BookLanguageResolver`'a verilen `catalog()` kümesi bu kodu da içerir.
- İki düzeyli algılayıcı (Rust `ota/detect.rs`):
  1. **Yazı**: harflerin ≥ %60'ı Arap bloğundaysa ikinci düzey çalışır.
  2. **Dil, kural sezgisi** (kodda, ≈ 3 KB, paketsiz çalışır): normalleştirilmiş belirteçlerde ipucu sayımı.
     - Osmanlıca ipuçları: `لر`, `لری`, `لرك`, `ده`, `دن`, `ایله`, `ایچون`, `ایدی`, `ایدر`, `اولوب`, `اولان`, `دیو`, `بر`, `بو`, `شو`; `ڭ`; `-مق`/`-مك` mastar sonu.
     - Farsça: `را`, `است`, `می‌` öneki, ZWNJ ile ekler.
     - Arapça: `ال` yoğunluğu, `الذي`/`التي`, `ة` yoğunluğu.
     - Karar: 100 kelimede Osmanlıca ipucu ≥ 3 ve Osmanlıca puan > Farsça + Arapça puan → `ota`.
  3. **Küçük n-gram modeli** (paket içinde, < 0,5 MB, 1–4 harf n-gram Naive Bayes): kural sezgisi kararsız kaldığında çalışır.
- Bağlantı: `BookLanguageResolver`'a verilen `detect` sarmalanır: CLD2 `fa`/`ar`/`ur` derse veya metin Arap harfliyse sonuç Osmanlıca algılayıcıya sorulur. Mevcut oylama kuralları (ön + gövde, çoğunluk) aynen geçerlidir.
- Kısa satırda algılama güvenilmez. Bu yüzden kitap düzeyinde karar verilir. Kullanıcı "Kaynak dil" seçiminden "Osmanlıca"yı elle seçebilir; seçim `book_settings.sourceLanguage` içinde saklanır (mevcut).
- Bölüm düzeyi: Osmanlıca kitap içindeki Arapça/Farsça alıntı cümleleri aynı sınıflandırıcıyla işaretlenir (`quote = AR | FA`). Bu cümleler aktarılmaz; panelde "Arapça alıntı — aktarılmadı" notu ile orijinal gösterilir. Kural, paketsiz çalışma ve karışık cümle: bölüm 19.10.
- Tarayıcıda çekilen Osmanlıca oturumda dil girişte seçildiği için algılama gerekmez.

### 8.2 Dijital Osmanlıca PDF
1. MuPDF çıkarımı değişmez (`book_extract.rs`).
2. **Arapça katlama** (`TextNormalizer`, yalnız Arap harfli satırlarda): U+FB50–U+FDFF ve U+FE70–U+FEFF sunum biçimleri temel harfe çevrilir. Lam-elif bağları (U+FEF5–U+FEFC) iki harfe açılır; harf kenarı `expandLigatures` kuralıyla bölünür. Böylece vurgu kutuları bozulmaz.
3. **Kalite kapısı** (`OttomanTextGate`, yalnız `ota` kitapta, sayfa başına):
   - Arap bloğu harf payı ≥ %70,
   - Özel kullanım alanı (PUA) ve U+FFFD payı ≤ %2,
   - Sözlük paketi kuruluysa sözlük isabet oranı ≥ %40.
   - Geçemezse sayfa "metin katmanı güvenilmez" sayılır ve OCR'a gider. Panelde not çıkar: "Bu sayfanın metin katmanı bozuk. Sayfa görüntüden okundu." Kullanıcı "Metin katmanını kullan" ile geri dönebilir; seçim kitap için saklanır (`book_settings.trustTextLayer`).
4. Kütüphane PDF'lerindeki görünmez OCR katmanı (Internet Archive vb.) aynı kapıdan geçer. Kullanıcı her sayfada "Yeniden tanı" diyebilir.
5. Karışık satırlar (Osmanlıca + Latin/Fransızca): `java.text.Bidi` yolu bugün de çalışır; regresyon testi eklenir.
6. Kapı eşikleri O0 ölçümünde ayarlanır. `page_texts.extractorVersion` artırılır; eski önbellek geçersiz olur.

### 8.3 Matbu Nesih OCR
- **Tanıyıcı**: `OttomanPrintedRecognizer` (Kotlin) → `ota/ocr.rs::recognize_ottoman_page(models, image, options, cancel)`.
- Hat: `detect_only_image(Still)` → kutular dikeyde %15 genişletilir (nokta, hareke ve ی/ن kuyrukları kırpılmasın) → `dewarp_strips` → satır başına `recognize_strip_firings(PpocrScript::Arabic)` → görsel sıradan mantıksal sıraya çevrim → kelimeler boşluktan bölünür. Kelime kutusu ve kelime güveni görsel sıradaki `at` konumlarından üretilir (bölüm 19.7).
- Model seçimi:
  1. İnce ayarlı `okumahane-ota-rec` paketi kuruluysa o.
  2. Değilse upstream `ocr-ppocr-arabic` paketi (2,18 MB; özet tablosuna eklenir).
  3. İkisi de yoksa `NeedsPack`. Arayüz boyutu gösterir.
- **Kelime güveni**: kelimedeki en düşük harf puanı. Harf aralığı satır medyanının 2,5 katını aşarsa (düşmüş harf olabilir) kelime CHECK olur (tarama kuralıyla aynı). Sözlük isabeti +0,10, ıska −0,10. Başlangıç eşikleri: OK ≥ 0,80; CHECK 0,45–0,80; UNREADABLE < 0,45. Eşikler ölçüm setinde "işaretsiz kelimelerin ≥ %95'i doğru" hedefine göre ayarlanır.
- Sonuç iki yere gider:
  - Kitap okuyucu: `PageText` (mevcut OCR yolu gibi) + kelime güvenleri. `page_texts.json` yeni isteğe bağlı alan `wordLevels` taşır; eski okuyucu bunu yok sayar.
  - Tarayıcı: `RecognizedPage` (`direction = RTL`, `script = "Arab"`, `recognizer_id = "ottoman-print"`).
- İnce ayarlı paket ancak ölçüm kapısını geçerse gönderilir (bölüm 11).

### 8.4 Latin harfe aktarım motoru
**Girdi**: Orijinal katmanın bir cümlesi (mantıksal sıra) + kelime güvenleri.
**Çıktı**: belirteç listesi. Her belirteç:
```
OtaToken {
  index, srcStart, srcEnd        // orijinal cümlede UTF-16 aralığı
  form                           // anahtar biçimi (normalleştirilmiş)
  latin: [Candidate]             // en çok 4 seçenek, puan sıralı
  chosen                         // seçilen aday (kullanıcı düzeltmesi önce gelir)
  source: LEXICON | MORPH | RULE | USER | QUOTE | NUMBER | PUNCT
  level: OK | CHECK | GUESS      // GUESS = harf kuralıyla tahmin
  ocrLevel: OK | CHECK | UNREADABLE
}
Candidate { text, score, stem?, suffixes?, lexId? }
```

**Adımlar** (Rust `ota/translit.rs`). Puanlama, "fark küçük" eşiği ve düzey kuralları bölüm 19.4'tedir:
1. **Anahtar normalleştirme** (yalnız arama için; görünen metin değişmez): `ك`/`ک` → `ک`; `ي`/`ى`/`ی` → `ی`; harekeler ve tatvil (ـ) silinir; ZWNJ/ZWJ silinir; Fars rakamları ↔ Arap rakamları tek biçime.
2. **Kullanıcı sözlüğü**: biçim `ota_user_lexicon` içindeyse o seçilir (`USER`, OK).
3. **Tam kelime sözlükte**: adaylar sıklık sırasıyla (`LEXICON`). Tek aday → OK. Birden çok aday ve fark küçük → CHECK, seçenekler görünür.
4. **Ek çözümleme** (`MORPH`): en uzun sözlük kökü + sağdan ek zinciri. Ek tablosu pakettedir (örnek: `لر` → -lar/-ler, `ده` → -da/-de, `دن` → -dan/-den, `لری` → -ları/-leri, `ك` → -ın/-in/-un/-ün). Ünlü uyumu kökün Latin biçimindeki son ünlüden seçilir. Kök Arapça/Farsça ise uyum istisnaları sözlükteki işaretten gelir (`kalın`/`ince` zorlaması; ör. saat → saatler, hayal → hayaller; istisna sözlükte işaretli).
5. **İzafet**: iki ardışık Arapça/Farsça kökenli ad ve ilkinin sonunda yazılmayan kesre: aday "-ı/-i" ekli ve eksiz üretilir; izafet eklenmişse CHECK. Sözlükte kalıplaşmış tamlama (`devlet-i aliyye`) varsa tam eşleşme önce gelir.
6. **Harf kuralı** (`RULE`, son çare): ünsüz tablosu (ب b/p, ت t, ث s, ج c, چ ç, ح h, خ h, د d, ذ z, ر r, ز z, ژ j, س s, ش ş, ص s, ض z, ط t, ظ z, ع ', غ ğ/g, ف f, ق k, ک k/g/ğ/n, گ g, ڭ n, ل l, م m, ن n, و v/o/ö/u/ü, ه h/a/e, ی y/ı/i). Yazılmayan ünlüler uyumla tahmin edilir. Sonuç her zaman GUESS işaretlidir ve panelde "?" taşır.
7. **Sayı ve noktalama**: Arap/Fars rakamları Latin rakama; `،` → `,`, `؛` → `;`, `؟` → `?`, `۔` → `.`.
8. **Alıntı**: cümle `quote` işaretliyse aktarılmaz (`QUOTE`).
9. OCR düzeyi UNREADABLE olan kelime aktarılmaz; Latin katmanda "[okunamadı]" yer tutucusu durur. Uydurma yapılmaz.

**Hedef yazım**: sade Latin (ç ş ğ ı ö ü). Anlamı değiştiren yerde düzeltme işareti (kâtib, hâl, âlem). Akademik biçim sözlükte ayrı alan olarak saklanır; v1'de gösterilmez.

### 8.5 Sözlük paketi: biçim, kaynak, lisans, üretim
**Paket** `okumahane-ota-lex-v1` (tahmin 4–10 MB, tek zip `ota_lex_v1.zip`). Dosya biçimleri ve sürüm kuralı bölüm 19.5'tedir:
```
ota_lex_v1/
  manifest.json      sürüm, kaynak listesi + lisans + commit/özet, üretim tarihi, kayıt sayıları
  forms.fst          fst::Map: anahtar biçim → kayıt kümesi başlangıcı
  records.bin        kayıt dizisi (uzunluk önekli, küçük ikili):
                     latin[] (sade), latinScholarly?, origin(AR|FA|TR|MIX), harmony(KALIN|İNCE|?),
                     pos?, freq (u16), modern[] (sadeleştirme karşılıkları), gloss (kısa anlam),
                     sourceIds[] (manifest'teki kaynak sırası), bayraklar (güvenli değiştirme, doğrulanmadı)
  suffixes.tsv       ek tablosu: Arap yazımı, Latin biçimleri, uyum sınıfı, sıra kısıtı
  phrases.fst        kalıplaşmış tamlama ve deyimler → kayıt
  langid.bin         1–4 harf n-gram modeli (ota/fa/ar/ur)
  LICENSES/          her kaynağın lisans metni + atıf
```
Okuma: `fst` kütüphanesi (tarama planı E2'de bindings'e girer). Dosya bir kez belleğe okunur; açık tutulan bellek ≤ 15 MB.

**Kaynaklar** (yalnız ticari kullanıma açık lisans veya kamu malı):

| Kaynak | İçerik | Lisans | Kullanım | Durum |
|---|---|---|---|---|
| `TurkOpenDataOrg/Ottoman2Turkish_dictionary` (HF) | Osmanlıca kelime → anlam çiftleri | Apache-2.0 (araştırma notu) | Sadeleştirme ve anlam tohumu | Lisans dosyası yeniden doğrulanacak |
| LATOC (Zenodo 19445113) | 13,2 M kelime Latin harfli Osmanlıca metin | CC-BY-4.0 | Latin baş kelime listesi ve sıklık; ek istatistiği | Atıf zorunlu |
| Redhouse, *A Turkish and English Lexicon* (1890) | Arap harfli madde + okunuş + İngilizce anlam | Kamu malı (yayın 1890, yazar ö. 1892) | Arap yazım ↔ Latin okunuş çiftlerinin ana kaynağı | Tarama kaynağının (IA/HathiTrust) kullanım koşulu doğrulanacak |
| Şemseddin Sâmi, *Kâmûs-ı Türkî* (1899–1901, özgün baskı) | Arap harfli madde + Osmanlıca tanım | Kamu malı (yazar ö. 1904) | Köken işareti, anlam, sadeleştirme | Yalnız özgün baskı. Modern Latin baskılar telifli, kullanılmaz |
| Ahmed Vefik Paşa, *Lehçe-i Osmânî* (1876) | Türkçe kökenli kelimeler | Kamu malı | Türkçe kök ve uyum bilgisi | Tarama kaynağı doğrulanacak |
| Kendi kurallarımız (ek tablosu, harf tablosu) | — | GPL-3.0 (bizim) | — | — |
| `Anadilorg/Anadil_Ottoman_Wordlist` | Kelime listesi | Belirsiz | Lisans netleşene kadar kullanılmaz | — |
| Vikisözlük Osmanlıca maddeleri | Yazım + okunuş | CC-BY-SA | Arap yazım ↔ okunuş çiftleri (Redhouse'tan sonra) | Kullanılır (kullanıcı kararı, bölüm 19.11); sözlük paketi CC-BY-SA + atıf |

Kullanılmaz: Kubbealtı ve diğer ticari sözlükler, osmanlica.com, OTC/HisTR/OTA-BOUN (CC BY-NC-ND), tüm `enesyila` NC verileri, Kotek37 setleri (yanlış yön, NC/lisanssız).

**Üretim** (`tools/ota/`, Mac/CI, çıktı depoya girmez, pakete girer). Kaynak sırası, yedek yol ve zaman sınırı bölüm 19.1'dedir:
1. Kamu malı sözlük taramaları indirilir (kaynak URL ve SHA-256 manifest'e yazılır).
2. Sayfalar kendi OCR'ımızla okunur: Arap harfli sütun Osmanlıca tanıyıcı ile, Latin/İngilizce sütun Latin v5 ile. Madde ayrıştırıcı baş kelime, okunuş ve anlamı ayırır.
3. Elle doğrulama: rastgele %5 örnek gözle kontrol edilir; madde hata oranı manifest'e yazılır. Doğrulanmamış madde `freq` düşük ve "doğrulanmadı" bitiyle girer.
4. Redhouse akademik okunuşu sade Latin'e mekanik çevrilir (ḳ→k, ā→a/â kuralı).
5. LATOC sıklığı Latin biçimlere eklenir. Arap yazımı olmayan LATOC kelimesi tek başına girmez (yalnız sıklık kanıtı).
6. Sadeleştirme karşılıkları: Ottoman2Turkish + Kâmûs tanımlarından kısa karşılık. Bir kelimeye en çok 3 karşılık. Karşılık seçimi kuralı belgelenir.
7. Derleme betiği kararlıdır: aynı girdi → aynı bayt. Paket özeti `pack_digests.json`'a yazılır.
8. Üçüncü taraf betik çalıştırılmaz; yalnız veri dosyaları kullanılır.

Gerçekçi not: Kamu malı sözlüklerin OCR'ı ve ayrıştırılması bu modülün en uzun işidir. İlk sürüm 20–40 bin madde hedefler. 126 bin maddelik akademik sistemlerin doğruluğuna ilk sürümde ulaşılmaz. Sayılar ölçülür ve dürüstçe yazılır.

### 8.6 Günümüz Türkçesi katmanı (sadeleştirme)
- v1 = **kelime sadeleştirme**: Latin katmanın her belirteci için kayıtta `modern[0]` varsa ve kayıt "güvenli değiştirme" işaretliyse kelime değiştirilir. Değilse Latin biçim kalır.
- Ekler korunur: kök değişince ek, yeni kökün ünlü uyumuna göre yeniden üretilir (ör. "kütübhâneler" → "kitaplıklar"). Ek üretimi başarısızsa değiştirme yapılmaz.
- İzafet zincirleri ve kalıplaşmış tamlamalar `phrases.fst`'ten gelir ("hükûmet-i seniyye" → "Osmanlı hükümeti"). Eşleşme yoksa dokunulmaz.
- Sözdizimi değiştirilmez. Akıcı çeviri iddiası yoktur.
- Her cümle başında küçük etiket: "Taslak · sözcük sadeleştirme". Değiştirilen kelimenin altı noktalı çizgilidir.
- **Anlam kartı**: herhangi bir katmanda kelimeye dokununca alt sayfa açılır:
```
┌ ‏کتبخانه‏ ────────────────────────────── ✕ ┐
│ Latin harfli: kütübhâne                     │
│ Günümüz: kitaplık, kütüphane                │
│ Köken: Arapça + Farsça                      │
│ Anlam: Kitapların saklandığı yer.           │
│ Kaynak: Kâmûs-ı Türkî (1901)                │
│ [Okunuşu düzelt] [Karşılığı değiştir]       │
└─────────────────────────────────────────────┘
```
- Sözlükte olmayan kelimede kart "Sözlükte yok" der. Anlam uydurulmaz.
- Kendi küçük modelimiz geldiğinde (ayrı tasarım) çıktısı aynı katmanda "Taslak · model" etiketiyle gösterilir ve `segment_translations` (`pair = "ota_latn>tr"`) içinde önbelleğe alınır.

### 8.7 Güven işareti ve kullanıcı düzeltmesi
Üç katmanın her biri kendi işaretini taşır. İşaretler birbirine karışmaz:

| Katman | İşaret | Anlam |
|---|---|---|
| Orijinal | sarı alt çizgi (CHECK), kırmızı kesik çerçeve (UNREADABLE) | OCR emin değil |
| Latin harfli | "?" üst simge (GUESS), iki nokta (seçenek var, CHECK) | Okunuş tahmin veya belirsiz |
| Günümüz | noktalı alt çizgi | Kelime değiştirildi; dokununca kaynak görünür |

- Renk tek başına anlam taşımaz: simge + TalkBack etiketi ("kontrol et", "okunuş tahmini", "sadeleştirildi").
- Sayfa özeti panelin üstünde: "Otomatik tanıma · 12 kelime kontrol bekliyor · 5 okunuş tahmini".
- **Düzeltme türleri**:
  1. Orijinal kelime (OCR hatası): satır içi düzenleme. Kayıt `ota_fixes(layer = ORIG)`. Latin ve Günümüz katmanı hemen yeniden üretilir.
  2. Latin okunuş: seçenek şeridinden seçim veya serbest yazım. "Her yerde böyle oku" seçilirse `ota_user_lexicon` içine; değilse yalnız bu yer (`ota_fixes(layer = LATN)`).
  3. Günümüz karşılığı: "Karşılığı değiştir". Aynı iki seçenek.
- Düzeltme hiçbir zaman otomatik uygulanmaz. Öneri her zaman kullanıcı onayı ister.
- Düzeltmeler cihazda kalır, yedeğe girmez, Ayarlar'dan silinir. Ağa gitmez.
- Bağlantı: düzeltme kaydı (sayfa, karakter başlangıcı, kaynak kelime) taşır. Sayfa yeniden tanınırsa yalnız kaynak kelimesi hâlâ aynı olan düzeltmeler uygulanır. Uygulanamayanların sayısı gösterilir: "3 düzeltme yeni metne uymadı."

### 8.8 Kamera ve galeri (tarayıcı ek yeri)
- Tarayıcı girişinde "Belge / El yazısı" seçiminin yanında "Dil: Türkçe / Osmanlıca" seçimi. Seçim oturumda saklanır (`scan_sessions.language`, Osmanlıca göçünde eklenir; varsayılan `tr`).
- Osmanlıca + Belge → `OttomanPrintedRecognizer` (`id = "ottoman-print"`).
- Osmanlıca + El yazısı → Rika paketi kuruluysa `OttomanRikaRecognizer` (`id = "ottoman-rika-exp"`); değilse `Unsupported`. Sayfa Görüntü PDF olur, kullanıcıya "Rika tanıma deneysel ve kurulu değil" denir, elle yazım alanı sunulur.
- Sayfa işleme hattı aynıdır (yazıdan bağımsız).
- Hibrit PDF: görünmez katmana **orijinal** (Arap harfli) metin yazılır. Tarama T2'deki RTL gidiş-dönüş testi bu yolu kanıtlar. Latin ve Günümüz katmanları PDF'e girmez; kitap okuyucuda üretilir.
- Kitaplığa giren tarama `origin = scan` (veya `handwriting`), `originMeta.lang = "ota"`. `book_settings.sourceLanguage = "ota"` içe alırken yazılır; algılama atlanır.
- İnceleme ekranı (tarama E1) Osmanlıca sayfada RTL metin alanı ve Osmanlıca harf geçişleri önerir (ك/ک, ه/ة, ی/ى, nokta sayısı karışıklıkları: ب/ت/ث/ن/ی).

### 8.9 Rika el yazısı (deneysel)
- Aday: Azra-1-Mini-0.8B (Apache-2.0, Qwen3.5 tabanı; bildirilen karakter doğruluğu ≈ %67, CER ≈ %33). MNN int4'e çevrilir (≈ 0,55–0,65 GB, tahmin).
- Önkoşul (O6 başı): mevcut MNN derlemesinde LLM modülü var mı; yoksa eklenmesinin APK ve lisans bedeli. Bedel kabul edilemezse Rika "desteklenmiyor" kalır ve bu belgeye yazılır.
- Sonuç (2026-12-25, O6 fizibilitesi): **desteklenmiyor.** MNN LLM modülünün en küçük arm64 `.so`'su 969 776 bayt ölçüldü (alt sınır); ABI başına 150 KB sınırını aşar. Aşağıdaki maddeler uygulanmadı; ayrıntı DECISIONS.
- Açılış: Ayarlar > Osmanlıca > "Rika el yazısı (deneysel)". Açıklama: boyut, bellek, yavaşlık, doğruluk. Kullanıcı açık onay verir. Sonra paket iner.
- Yetenek kapısı: toplam RAM ≥ 3,5 GB ve iş başında boş bellek ≥ (O6'da ölçülen tepe + 300 MB). Değilse "Bu cihazda bellek yetmez" der, çalışmaz (bölüm 19.9).
- Çalışma: önce OCR motor önbellekleri bırakılır (`release_book_ocr_cache`), anlatım duraklatılır. Satır kesme mevcut el yazısı satır düzeltme kuralıyla. Satır başı 3–8 sn (tahmin), sayfa 1,5–4 dk. İlerleme ve iptal var.
- Çıktı: her satır CHECK; model güveni yoksa kelime güveni yoktur. Panel üstünde kalıcı not: "Deneysel el yazısı tanıma. Metin büyük olasılıkla hatalı. Görüntü ile karşılaştırın."
- Görüntü ile yan yana inceleme ekranı (tarama E1) zorunlu adımdır; incelenmemiş Rika sayfası Hibrit PDF'te "doğrulanmadı" notu taşır.

### 8.10 Seslendirme ve vurgu
- `NarrationSourceResolver`'a Osmanlıca dalı:
  - `ReadMode.TRANSLATION` → Günümüz Türkçesi katmanı, ses `tr`, `normalize = true`.
  - `ReadMode.ORIGINAL` → Latin harfli katman, ses `tr`, `normalize = true`. Arap harfli metin seslendirilmez (Osmanlıca ses yok).
- Metin `OttomanLayers.sentence(segment, layer)` ile alınır. Bergamot çağrılmaz.
- UNREADABLE kelime ve alıntı cümle atlanır. Atlanan alıntıda kısa ses yerine sessizlik + panelde not.
- Sözlük paketi yokken anlatım paket kartı göstermez; kural okunuşlarını okur ve çubukta "Sözlük paketi yok; okunuşlar tahminidir." notu verir (bölüm 19.12).
- Vurgu: `NarrationItem.spans` kaynak cümlenin kutularıdır (bugünkü çeviri anlatımı ile aynı kural). Okunan Günümüz cümlesi panelde, kaynak Osmanlıca cümle sayfa görüntüsünde vurgulanır. Cümle kimliği (`segmentId`) üç katmanda aynıdır; kaldığı yer bozulmaz.
- Kelime düzeyi eşleme belirteç tablosunda vardır (`srcStart/srcEnd` ↔ Latin/Günümüz aralığı). v1 bunu dokunma ve katmanlar arası seçim için kullanır. Kelime düzeyi anlatım vurgusu bu taşın dışındadır.
- Sesli okumada eski kelime okunuşu: Latin katmandaki düzeltme işaretli harfler (â, î, û) Türkçe ses normalleştiricisinde düz harfe çevrilir; espeak/Piper bunu doğal okur (cihazda dinleme testi).

### 8.11 Bileşen sınırları
| Bileşen | Sorumluluk | Bağımlılık |
|---|---|---|
| `ota/normalize.rs` | Anahtar biçim, sunum biçimi katlama tablosu | yok |
| `ota/detect.rs` | Yazı + dil sezgisi, n-gram modeli | `langid.bin` (isteğe bağlı) |
| `ota/ocr.rs` | Şerit yolu, harf güveni, mantıksal sıra | translator-ocr public API |
| `ota/lexicon.rs` | Paket açma, arama, sürüm | `fst` |
| `ota/translit.rs` | Belirteçleme, aday üretimi, ek çözümleme, kurallar | `lexicon`, `normalize` |
| `ota/simplify.rs` | Güvenli değiştirme, ek yeniden üretimi, tamlama | `lexicon`, `translit` |
| `OttomanLayers` (Kotlin) | Katman üretimi, LRU, düzeltme uygulama | uniffi, Room |
| `OttomanPrintedRecognizer`, `OttomanRikaRecognizer` | `PageRecognizer` uygulamaları | `ota/ocr.rs`, paketler |
| `OttomanPacks` | Paket listesi, indirme/silme, özet | `PackInstaller` |
| Panel/okuyucu değişiklikleri | Katman seçici, işaretler, anlam kartı, alt alta görünüm | `OttomanLayers` |

Her Rust modülü host testleriyle tek başına sınanır. Kotlin tarafı JVM testleriyle (uniffi sahte nesneleri).

## 9. Veri modeli

Room elle göç (`Migration(N, N+1)`, bugün N = 3) + `MigrationTestHelper` testi. Göç O1'de eklenir; tüm Osmanlıca şema tek göçtedir (bölüm 19.8):

```
ALTER TABLE book_settings ADD COLUMN otaLayer TEXT                           -- null | ORIG | LATN | MODERN
ALTER TABLE book_settings ADD COLUMN trustTextLayer INTEGER NOT NULL DEFAULT 0  -- 1 = kalite kapısını atla
ALTER TABLE scan_sessions ADD COLUMN language TEXT NOT NULL DEFAULT 'tr'   -- tr | ota
CREATE TABLE ota_fixes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  bookId TEXT NOT NULL, pageIndex INTEGER NOT NULL,
  charStart INTEGER NOT NULL,      -- sayfa metninde UTF-16 konum
  layer TEXT NOT NULL,             -- ORIG | LATN | MODERN | QUOTE_OFF
  source TEXT NOT NULL,            -- düzeltilen kelime (bağlantı denetimi için)
  corrected TEXT NOT NULL,
  updatedAt INTEGER NOT NULL,
  FOREIGN KEY(bookId) REFERENCES books(id) ON DELETE CASCADE)
CREATE INDEX index_ota_fixes_book_page ON ota_fixes(bookId, pageIndex)
CREATE TABLE ota_user_lexicon (
  form TEXT PRIMARY KEY NOT NULL,  -- anahtar biçim
  latin TEXT, modern TEXT,
  count INTEGER NOT NULL DEFAULT 1,
  updatedAt INTEGER NOT NULL)
```

- Katman 2 ve 3 saklanmaz (deterministik). Bellek önbelleği anahtarı: (bookId, pageIndex, textRevision, lexicon sürümü, düzeltme sürümü).
- `page_texts.json` (mevcut JSON sütunu) geriye uyumlu yeni alanlar: `wordLevels` (OCR kelime güveni), `gate` (kalite kapısı sonucu). Yeni sütun yok. Eski satırlar okunmaya devam eder.
- `ota_fixes` ve `ota_user_lexicon` yedek dışıdır (tarama `user_words`/`corrections` ile aynı kural). Ayarlar > Osmanlıca > "Düzeltmeleri sil".
- Kitap silinince `ota_fixes` satırları kademeli silinir.
- Paket dosyaları: `filesDir/okumahane/ota/<paket>/`. Bellek önbelleği `onTrimMemory`'de boşalır.

## 10. Arayüz akışları

Ortak kural: Uygulama arayüzü Türkçe ve soldan sağadır. Yalnız Osmanlıca içerik sağdan soladır. Osmanlıca metin varsayılan olarak gövde yazısının 1,15 katı boyutta ve 1,6 satır aralığında çizilir (noktalar ve harekeler okunur kalsın). Yazı tipi sistem Noto Naskh; ڭ ve ۋ gibi harfler cihazda doğrulanır. Eksikse Amiri (OFL) isteğe bağlı yazı tipi paketi önerilir.

### 10.1 Telefon, dikey: okuyucu + panel
```
┌ Kitap adı ───────────────────── [⋮] ┐
│                                      │
│     sayfa görüntüsü (PDF)            │
│     okunan cümle vurgulu             │
│                                      │
├──────────────────────────────────────┤
│ [Orijinal][Latin harfli][Günümüz] ◀  │  katman seçici (segmented)
│ Otomatik tanıma · 12 kontrol · 5 ?   │
│ Taslak · sözcük sadeleştirme         │
│ Bu kitaplık, şehrin en eski          │
│ kitaplığıdır. ...                    │
│ [‹ 12/240 ›]          [▶ Dinle]      │
└──────────────────────────────────────┘
```
"Orijinal" seçiliyken panel metni sağa yaslı ve sağdan soladır:
```
│ ‏بو کتبخانه، شهرڭ اڭ اسکی‏           │
│ ‏کتبخانه‌سیدر.‏ ~~~~~ (sarı)          │
```

### 10.2 Alt alta görünüm (her cümle üç satır)
Katman seçicinin yanındaki "≡" ile açılır. Öğrenme ve karşılaştırma içindir.
```
│ ‏بو کتبخانه شهرڭ اڭ اسکی کتبخانه‌سیدر‏ │  Orijinal (RTL)
│ Bu kütübhâne şehrin en eski          │  Latin harfli
│ kütübhânesidir.                      │
│ Bu kitaplık şehrin en eski           │  Günümüz (taslak)
│ kitaplığıdır.                        │
│ ──────────────────────────────────── │
```
Kelimeye dokununca aynı kelime diğer iki satırda da vurgulanır (belirteç eşlemesi).

### 10.3 Tablet, yatay (Tab A9 ≈ 1006×600 dp)
```
┌ Kitap adı ─────────────────────────────────────────────────── [⋮] ┐
│                                │ [Orijinal][Latin][Günümüz] [≡]   │
│   sayfa görüntüsü              │ Otomatik tanıma · 12 kontrol      │
│   (vurgulu cümle)              │ Taslak · sözcük sadeleştirme      │
│                                │ Bu kitaplık, şehrin en eski ...   │
│                                │                                   │
│                                │ [‹ 12/240 ›]          [▶ Dinle]   │
└────────────────────────────────┴───────────────────────────────────┘
```
Yerleşim kuralı okuyucuda bugün nasılsa öyle kalır (genişlik ≥ 840 dp veya yatay → yan yana). Tablet dikeyde panel altta.

### 10.4 Kaynak dil seçimi
Kitap dili bilinmiyorsa veya kullanıcı değiştirmek isterse mevcut dil seçimi açılır. Listede "Osmanlıca (Arap harfli)" en üstte, Türkçenin hemen altında durur. Algılama Osmanlıca derse panelde bir kez not: "Bu kitap Osmanlıca olarak algılandı. [Değiştir]".

### 10.5 Paket gerektiğinde
```
│ [Orijinal][Latin harfli][Günümüz]    │
│ Latin harfli metin için Osmanlıca    │
│ sözlük paketi gerekli (6,2 MB).      │
│ [İndir]                              │
```
Boyut indirmeden önce görünür. İndirme iptal edilebilir. Paket silinince katman yine bu karta döner.

### 10.6 Düzeltme
Kelimeye uzun basınca:
```
┌ Okunuşu düzelt ─────────────────────── ┐
│ ‏کتبخانه‏   →  kütübhâne                 │
│ Seçenekler: [kütüphane] [kitabhâne]     │
│ [ ____________ ] serbest yazım           │
│ ( ) Yalnız burada   (•) Her yerde        │
│                    [Vazgeç] [Kaydet]     │
└──────────────────────────────────────────┘
```

### 10.7 Tarayıcı girişi
```
┌ Tara ── [Belge|El yazısı] [Türkçe|Osmanlıca] ┐
```
Osmanlıca + El yazısı seçilince tek satırlık not: "Yalnız Rika, deneysel. Kurulu değil. [Ayrıntı]".

### 10.8 Ayarlar > Osmanlıca
- Varsayılan katman: Günümüz / Latin harfli / Orijinal.
- Seslendirilecek katman: Günümüz / Latin harfli.
- Osmanlıca yazı boyutu.
- Paketler: Sözlük, Tanıyıcı, Rika (deneysel) — boyut, sürüm, kaynak, lisans, Sil.
- Düzeltmeleri ve kullanıcı sözlüğünü sil.

Erişilebilirlik: 48 dp hedef; katman seçicide TalkBack "Katman: Latin harfli, 3'te 2"; RTL metin TalkBack'te Arapça yerel ayarı ile okunur (`LocaleSpan("ar")`), Latin katman `tr`; büyük yazıda kırpılma yok. Tüm metinler `tr` ve `en` kaynaklarında.

## 11. Değerlendirme planı

Kural: yalnız sentetik veya kamu malı veri. Kişisel belge yok. NC veri yalnız yerel ölçüm içindir, depoya ve pakete girmez. Sayılar emülatör/host ve cihaz olarak ayrı etiketlenir.

### 11.1 Ölçüm aracı
`tools/eval/ota` (Rust host ikilisi, `bindings/examples/ota_eval.rs`, özellik `scan-eval`): görüntü + doğru metin → tanıyıcı → CER, WER, harf karışıklık tablosu (nokta grupları ب/ت/ث/ن/ی, ك/ک/گ, ه/ة, و/ۋ), güven kalibrasyonu (işaretsiz kelimelerin doğruluğu), sayfa süresi, tepe bellek. Aynı araç aktarım (Arap → Latin) ve uçtan uca (görüntü → Latin) ölçer.

Normalleştirme (ölçümden önce, iki tarafa aynı): kef/ye birleştirme, hareke silme, ZWNJ silme, boşluk sadeleştirme. Latin tarafında ayrıca düzeltme işareti katlamalı ve katlamasız iki sayı.

### 11.2 Veri setleri

| Set | İçerik | Lisans | Kullanım |
|---|---|---|---|
| S1 Sentetik matbu | Kamu malı Osmanlıca metin (ör. 1928 öncesi basılı eserlerin sözlükten doğrulanmış satırları) OFL Nesih yazı tipleriyle (Amiri, Noto Naskh Arabic, Scheherazade New) çizilir; kâğıt dokusu, bulanıklık, eğim, mürekkep taşması | OFL + kamu malı | Depoda üretici betik; çıktı depoda değil. CI'da 50 satırlık duman testi |
| S2 Akis test bölümü | 8.037 matbu Nesih satırı (1870–1928), Latin harfli doğru metin | Apache-2.0 | Uçtan uca (görüntü → Latin) CER/WER |
| S3 Kamu malı sayfalar | LoC (`amedhamid2` ve diğer koleksiyonlar) / Internet Archive'dan 30–50 matbu sayfa. Seçim kuralı ve öğe kimlikleri bölüm 19.3. Doğru metni ajanlar sözlüklerden ve Latin harfli kamu malı baskılardan kurar (bölüm 19.11) | Kamu malı görüntü | Gerçek baskı CER. Etiket: "insan doğrulaması yok" (zayıf kanıt) |
| S4 OpenITI MAKHZAN Osmanlıca satırları, OttomanNLP matbu sayfalar | Arap harfli doğru metin | CC-BY-NC-SA / CC-BY-NC | **Yalnız yerel ölçüm**. Eğitimde ve pakette yok |
| S5 Aktarım test seti | S5a: sözlük üretiminden ayrılmış 2.000 Redhouse maddesi (bağımsız okunuş). S5b: kurulmaz (insan doğrulayıcı yok, bölüm 19.11); ileride doğrulayıcı çıkarsa 300–500 cümle. Ayrıntı bölüm 19.2 | Kamu malı | Aktarım CER/WER. S5a kapıdır; S5b raporlanır |
| S6 Sentetik Rika | Aref Ruqaa (OFL) yazı tipi ile çizilmiş satırlar | OFL | Yalnız Rika duman testi. İyimserdir; gerçek el yazısını temsil etmez |
| S7 CHURRO Osmanlıca alt kümesi | 236 yazma sayfa (Nesih el yazısı) | CC-BY-4.0 | Yalnız bilgi amaçlı: "desteklenmiyor" kararının kanıtı |

`asparius/ottoman-ocr-8k` lisanssız olduğu için kullanılmaz. `bilirkesi/osmanlica-bench-v1` güveni düşük; en fazla duman testi.

### 11.3 Hedefler ve kapılar

| Ölçü | Set | Kapı / hedef |
|---|---|---|
| Arapça v5 sıfır atış CER | S1, S2 (uçtan uca), S3, S4 | Hedef yok. Taban çizgisi olarak ölçülür ve raporlanır |
| İnce ayarlı `ota-rec` CER | S3 temiz baskı + S2 uçtan uca | S2 uçtan uca CER'de tabana göre ≥ %30 göreli iyileşme **ve** S3'te ≤ %8. S3 sonucu "insan doğrulaması yok" etiketiyle yazılır. Geçmezse paket gönderilmez (bölüm 19.3) |
| İnce ayarlı `ota-rec` CER | S4 (görülmemiş dizgi) | Raporlanır. Beklenti %10–20. Kapı değil |
| Kelime güven kalibrasyonu | S1 + S3 | İşaretsiz kelimelerin ≥ %95'i doğru |
| Aktarım CER / WER (Arap doğru metinden) | S5a (kapı), S5b (rapor) | S5a: hatalı OK ≤ %5; kelime CER hedefi ≤ %8 (katlamalı). GUESS ve CHECK oranı raporlanır. S5b varsa WER ≤ %30 hedefi raporlanır |
| Uçtan uca CER (görüntü → Latin) | S2 | Raporlanır. Kapı değil |
| Algılama doğruluğu (ota/fa/ar/ur) | Paragraf düzeyi: Vikipedi fa/ar/ur + S1/S3 Osmanlıca | ≥ %95 paragraf; tek satır sonucu ayrıca raporlanır |
| Kalite kapısı | 10+ dijital Osmanlıca PDF (kamu malı, kütüphane OCR katmanlı ve sentetik bozuk ToUnicode) | Bozuk sayfaların ≥ %90'ı OCR'a gider; sağlam sayfaların ≤ %5'i gereksiz OCR'a gider |
| Sadeleştirme kontrolü | Rastgele 200 değiştirilmiş kelime (5 farklı kitap) | Kaynak sözlüğe göre doğru karşılık ≥ %90. Yanlışlar listelenir |
| Rika (deneysel) | S6 | Yalnız raporlanır. Arayüz her durumda "deneysel" der. Bellek kapısı ve O6 kabulü: bölüm 19.9 |

Dürüstlük kuralları:
- Sentetik sette ölçülen CER iyimserdir. Raporda bu cümle her zaman yer alır.
- Gerçek baskıda doğruluk cihazda, kullanıcının kendi kamu malı kitabıyla denenir ve "bekliyor" olarak raporlanır.
- Tahmin edilen sayı ölçülmüş gibi yazılmaz. Tablolar "ölçüldü / tahmin / bildirilen" etiketi taşır.

## 12. Güvenlik ve lisans

### 12.1 Güvenlik ve gizlilik
- [ ] Modül ağ çağrısı eklemez. Ağ yalnız kullanıcının başlattığı paket indirmesidir.
- [ ] Yeni izin yok.
- [ ] Paketler SHA-256 ile doğrulanır; uyuşmazlıkta dosya silinir, Türkçe hata.
- [ ] Paket dosyaları ayrıştırılırken sınırlar denetlenir: `manifest.json` sürümü, kayıt uzunluğu, dosya boyutu üst sınırı. Bozuk paket uygulamayı çökertmez; "paket bozuk, yeniden indir" der (host bulanık test, `records.bin` rastgele bayt).
- [ ] Düzeltmeler ve kullanıcı sözlüğü yedek dışı; Ayarlar'dan silinir.
- [ ] Günlüğe kitap metni, tanınan kelime, düzeltme yazılmaz.
- [ ] Ölçüm verisi `eval-data/` altında; `.gitignore` ve CI kontrolü bu yolu reddeder. NC setler hiçbir commit'e girmez.
- [ ] Rika modeli yüklenmeden önce bellek kapısı; bellek baskısında model bırakılır.
- [ ] Üçüncü taraf betik (Kraken, PaddleOCR eğitim betikleri) incelenmeden çalıştırılmaz; yalnız eğitim makinesinde, uygulamaya girmez.

### 12.2 Lisans tablosu

| Bileşen | Kod | Ağırlık / veri | Ticari kullanım | Durum |
|---|---|---|---|---|
| PP-OCRv5 Arapça tanıyıcı (upstream paket) | Apache-2.0 | Apache-2.0 | Evet | Gönderilir (upstream sunucudan) |
| İnce ayarlı `okumahane-ota-rec` | — | Bizim; yalnız CC0/Apache/CC-BY/kamu malı veri + sentetik | Evet | O5; eğitim veri manifestosu ile |
| Kraken Osmanlıca matbu model (Zenodo 7050342) | Apache-2.0 | CC0 | Evet | Yalnız öğretmen / sözde etiketleyici, eğitim makinesinde |
| Akis veri seti | — | Apache-2.0 | Evet | Ölçüm ve eğitim |
| LATOC | — | CC-BY-4.0 | Evet (atıf) | Sözlük sıklığı, sentetik metin |
| Ottoman2Turkish_dictionary | — | Apache-2.0 | Evet | Sözlük; lisans yeniden doğrulanacak |
| Redhouse 1890, Kâmûs-ı Türkî 1901, Lehçe-i Osmânî 1876 | — | Kamu malı | Evet | Tarama kaynağının koşulu doğrulanacak |
| Amiri, Noto Naskh Arabic, Scheherazade New, Aref Ruqaa | — | OFL-1.1 | Evet | Sentetik veri; Amiri isteğe bağlı yazı tipi paketi olabilir |
| CHURRO Osmanlıca alt kümesi | — | CC-BY-4.0 | Evet (atıf) | Yalnız ölçüm |
| Azra-1-Mini-0.8B | — | Apache-2.0 (bildirilen) | Evet | O6; model kartı ve taban model lisansı yeniden doğrulanacak |
| `fst` | MIT/Unlicense | — | Evet | Tarama E2 ile gelir |
| OpenITI MAKHZAN | — | CC-BY-NC-SA-4.0 | **Hayır** | Yalnız yerel ölçüm |
| OttomanNLP matbu sayfalar | — | CC-BY-NC-4.0 | **Hayır** | Yalnız yerel ölçüm |
| `enesyila` modelleri ve verileri | — | CC-BY-NC-4.0 | **Hayır** | Kullanılmaz |
| OTC, HisTR, OTA-BOUN | — | CC BY-NC-ND | **Hayır** | Kullanılmaz |
| YOLO Osmanlıca satır modeli | AGPL | NC | **Hayır** | Kullanılmaz |
| `asparius/ottoman-ocr-8k`, `MuhammetKasim/osmanli-ocr-trocr`, Kotek 4M | — | Lisans yok | **Hayır** | Kullanılmaz |
| Transkribus, ML Kit, osmanlica.com | özel | — | — | Kullanılmaz (bulut / kapalı) |

Her paketin içinde `LICENSES/` ve `MODEL_CARD.md` (kaynak URL, özet, lisans, eğitim verisi, ölçülen CER) bulunur. M7.4 lisans ekranına Osmanlıca bileşenleri eklenir.

## 13. Performans (4 GB)

| Ölçü | Hedef (G99, cihazda ölçülür) |
|---|---|
| Matbu OCR, 25–35 satırlık sayfa | 1–3 sn |
| OCR tepe ek PSS | ≤ 150 MB |
| Aktarım + sadeleştirme, sayfa | ≤ 30 ms |
| Sözlük paketi açık bellek | ≤ 15 MB |
| Algılama (kitap) | mevcut örnekleme süresine ≤ %10 ek |
| Katman değiştirme | ≤ 100 ms (bellek önbelleğinden) |
| Rika satır (deneysel) | 3–8 sn; tepe ≤ 1,2 GB; yalnız bellek kapısı geçerse |

- Sayfalar tek tek işlenir; büyük PDF'te bellek sayfa sayısıyla büyümez.
- OCR `HeavyWorkQueue` öncelik 2; anlatım TTS'i öncelik 0 önde kalır. Ön yükleme mevcut `PRIORITY_PREFETCH` ile.
- Katman 2/3 ana iş parçacığında çalışmaz (`Dispatchers.Default`).
- `onTrimMemory`: katman önbelleği ve sözlük kayıt önbelleği boşalır; sözlük yeniden açılabilir.
- Pil: sürekli iş yok. OCR yalnız görünen ve ön yüklenen sayfada.

## 14. Test stratejisi

- **Rust host** (`mac-check.sh` + CI): anahtar normalleştirme tablosu; sunum biçimi katlama (her blok için örnek); ek çözümleme (uyum, kalın/ince istisna); izafet adayları; harf kuralının GUESS döndürmesi; UNREADABLE kelimenin aktarılmaması; alıntı cümle atlama; paket ayrıştırıcı bulanık testi; algılayıcı (ota/fa/ar/ur örnek paragrafları); OCR şerit yolu S1 duman testi; mantıksal sıra (rakam koşusu içeren RTL satır); Hibrit PDF RTL gidiş-dönüş (tarama T2 testine Osmanlıca kelimeler).
- **JVM**: `OttomanTextGate` eşikleri; `TextNormalizer` lam-elif açma ve kenar bölme; `NarrationSourceResolver` Osmanlıca dalı; düzeltme bağlantısı (kelime değişince uygulanmama); `BookLanguageResolver` sarmalı (CLD2 `fa` + Osmanlıca ipucu → `ota`); katman önbellek anahtarı.
- **Robolectric**: Room v3→v4 göçü; paket indirme/silme/özet; Ayarlar > Osmanlıca modeli.
- **Enstrümantasyon (CI emülatör)**: sentetik Osmanlıca PDF (dijital) → algılama → panelde üç katman → anlam kartı → anlatım ilk cümle vurgusu; sentetik taranmış sayfa → OCR → işaretler; tarayıcıda Osmanlıca oturum → Hibrit PDF → kitaplık → panel; paket yokken kartlar; ekran görüntüsü testleri telefon/tablet, dikey/yatay.
- **Gerçek kullanıcı turu** (her aşama sonunda): yerel emülatörler 5554 (tabA9, release) ve 5556 (t14, debug), dikey ve yatay, büyük yazı, TalkBack kısa turu, uçak modu. Ekranlar `~/OkumaHane-ekranlar/OS/<aşama>/`.
- Her görev: önce kırmızı test, sonra yeşil; ktlint ve detekt temiz.

### Yalnız cihazda (Tab A9 ve bir telefon) — bekliyor
- Sistem Noto Naskh'ta ڭ, ۋ, پ, چ, ژ, گ çizimi (API 23–36 aralığında elde ne varsa).
- Gerçek matbu kitap fotoğrafı ile OCR (kullanıcının kamu malı kitabı; veri cihazda kalır).
- Performans tablosu, tepe PSS, ısı, pil.
- Türkçe sesin Günümüz/Latin katmanı okuması (â/î/û, eski kelimeler).
- Rika: gerçek süre ve bellek; bellek kapısının gerçek davranışı.

## 15. Aşamalar

Tüm aşamalar tek kilometre taşıdır (OS). Push yalnız OS sonunda yapılır. Her aşama yerel commit'lerle ilerler ve kendi turunu yapar.

| Aşama | İçerik | Bağımlılık | Kabul |
|---|---|---|---|
| **O0 Ölçüm** | `ota_eval` aracı; S1 üretici; S3 sayfa seçimi ve öğe kimlikleri; Arapça v5 taban ölçümü (S1, S2, S3, S4); MuPDF ile dijital Osmanlıca PDF denemesi; sözlük kaynak denetimi (bölüm 19.1 adım 0); doğrulanacak iki kod sorusu (unclip, MNN-LLM) | Tarama Task 12–14 develop'ta | Taban tablosu DECISIONS'ta |
| **O1 Dil ve orijinal katman** | `ota` kodu; algılayıcı (kural); kaynak dil seçimi; Arapça katlama; kalite kapısı; Osmanlıca tanıyıcı (Arapça v5, harf güveni); `page_texts` yeni alanları; panel Orijinal katmanı ve işaretler; Segmenter Osmanlıca kuralı (seyrek noktalamada satır sonu ve en çok 40 kelime ile bölme); Room göçü; alıntı işareti (kural) | O0 | Dijital ve taranmış sentetik kitap panelde doğru RTL; işaretler görünür |
| **O2 Latin harfli katman** | Sözlük üretim araçları; `okumahane-ota-lex-v1` (ilk sürüm, zaman sınırlı); `ota/translit.rs`; katman seçici; seçenekler; düzeltme; n-gram algılayıcı | O1 | S5a kapısı (hatalı OK ≤ %5); madde sayısı ve kapsama yazıldı; düzeltme kalıcı |
| **O3 Günümüz Türkçesi + ses** | `ota/simplify.rs`; anlam kartı; alt alta görünüm; anlatım dalı; vurgu; Ayarlar > Osmanlıca | O2 | 200 kelime kontrolü; anlatım + vurgu turu |
| **O4 Tarayıcı entegrasyonu** | Dil seçimi; `OttomanPrintedRecognizer` tarayıcıda; Hibrit PDF RTL katman; inceleme ekranında Osmanlıca öneriler | O1, Tarama E1 (Task 12, 13, 16, 17) | Çek → PDF → kitaplık → panel turu |
| **O5 İnce ayarlı tanıyıcı** | Eğitim (kendi makine / ücretsiz GPU): Kraken CC0 sözde etiket + S1 sentetik + Akis; Paddle → ONNX → MNN int8; kapı (bölüm 11.3) | O0 | Kapı geçti → paket; geçmedi → Arapça v5 kalır, sonuç yazılır |
| **O6 Rika (deneysel)** | MNN-LLM fizibilitesi; dönüşüm; yetenek kapısı; deneysel akış | O4 | Bölüm 19.9. Fizibilite yoksa veya Tab A9'da kapı geçmezse "desteklenmiyor" kararı da geçerli sonuçtur |

Yayın: O2 (sözlük), O5 (tanıyıcı) ve O6 (Rika) paketleri fork GitHub Release'e yüklenir. **Her ilk yüklemeden önce** kullanıcıya dosya adı, boyut, SHA-256, kaynaklar ve lisans gösterilir; açık onay beklenir. Onay yoksa paket "yayın bekliyor" kalır, uygulama paketsiz yolla çalışır.

Tahmini süre: 12–16 saat ajan çalışması. Bu tahmin sözlük işinin zaman sınırına (bölüm 19.1) dayanır. Sözlük OCR'ı ve elle doğrulama tam yapılırsa süre aşılır. Sözlük üretimi (O2) ve eğitim (O5) en belirsiz kalemlerdir.

## 16. Riskler

1. **Veri kıtlığı ve lisans.** En iyi Osmanlıca setler NC. Önlem: CC0 öğretmen, kamu malı tarama, sentetik veri, paket başına eğitim veri manifestosu.
2. **Görülmemiş dizgide tavan.** 4B model bile ≈ %10 CER. Önlem: işaretler, dürüst metin, orijinal her zaman görünür.
3. **Aktarım belirsizliği** (yazılmayan ünlüler, eşyazımlılar, bitişik kelimeler). Önlem: seçenekler, GUESS işareti, kullanıcı sözlüğü.
4. **Sözlük üretim yükü.** Kamu malı sözlüklerin OCR'ı uzun sürer. Önlem: ilk sürüm 20–40 bin madde; kapsama oranı ölçülür ve yazılır.
5. **Algılayıcı kırpması** (noktalar, harekeler). Önlem: kutu genişletme, S1/S3 ölçümü.
6. **Yazı tipi kapsamı** (ڭ). Önlem: cihazda test; gerekirse Amiri paketi.
7. **Seyrek noktalama.** Çok uzun cümleler anlatımı ve paneli bozar. Önlem: Segmenter kuralı, test.
8. **MNN-LLM yokluğu** Rika'yı engelleyebilir. Önlem: O6 fizibilite adımı; "desteklenmiyor" meşru sonuçtur.
9. **Upstream katalog ayrışması.** `ota` upstream'de yok. Önlem: uygulamaya ait liste; upstream katalog değişmez.
10. **Ekip içi bilgi.** Osmanlıca okuyabilen bir doğrulayıcı olmadan gerçek CER doğru metni zayıf kalır (açık soru 1).
11. **Rakam sırası.** translator-ocr `reverse_visual_to_logical` (crates/translator-ocr/src/ppocr.rs, `is_ltr_run_char`) Arapça-Hint (U+0660–U+0669) ve Fars (U+06F0–U+06F9) rakamlarını LTR dizisi saymaz. Bu yüzden görsel sıradan mantıksal sıraya çevirirken bu rakamları tek tek ters çevirir (resimde ١٢٩٣, çıktı ٣٩٢١). ASCII rakamlar doğru kalır. Tanıyıcının kendisi sırayı bozmaz. Arapça-Hint rakamla basılmış her sayı ters okunur. Sorun yalnız Osmanlıca'ya özgü değildir: bugünkü Arapça ve Farsça kitap OCR yolu da aynı hatayı verir. Kanıt sentetiktir: tek bir deneme seti (4 rakamlı tarih, 17 harflik satır, CER 0,235); gerçek sayfada ölçülmedi. Ölçüm bu hatayı doğru sayar. Önlem: O2 (Task 7). Kök neden düzeltmesi: `is_ltr_run_char` içine U+0660–U+0669 ve U+06F0–U+06F9 eklenir (translator-rs değişikliği), ya da uygulama tarafında aynı kuralla çalışan bir son işlem (bu rakam dizilerini yeniden ters çevirir) ve test eklenir. Düzelene kadar bu sayılar GUESS işaretlidir.

## 17. M5–M7 ilişkisi

- Açılış ekranı hızlı eylemleri (Kitap ekle / Belge tara / El yazısı): "Belge tara" ve "El yazısı" tarayıcıyı açar; Osmanlıca seçimi tarayıcı girişindeki dil seçimidir. M5–M7 ek iş yapmaz.
- İçindekiler / bölüm gezintisi: Osmanlıca PDF'in anahatları (outline) mevcut `flatten_outline` ile gelir; başlıklar RTL çizilir. Anahat yoksa M5–M7'nin sayfa tabanlı gezintisi geçerlidir.
- AIDL kapatılır; `ota` dışa açılmaz.
- Ayarlar > Osmanlıca, M5–M7'deki Ayarlar düzenine bir bölüm olarak girer (Gelişmiş altında değil).
- Yeni ekranlar M6.1 ekran matrisine, yeni bileşenler M7.4 lisans envanterine eklenir.

## 18. Kullanıcıya açık sorular

Üç soru da cevaplandı; cevaplar bölüm 19.11'dedir.

1. **Gerçek baskı doğru metni.** Kamu malı 30–50 Osmanlıca sayfanın doğru metnini kim doğrulayacak? Seçenekler: (a) siz veya Osmanlıca okuyan bir tanıdığınız kısa bir kontrol yapar; (b) yalnız sözlük destekli ajan kontrolü yapılır ve sonuç "doğrulayıcısız" diye etiketlenir. (b) seçilirse gerçek baskı CER'i zayıf kanıt sayılır. Bu cevap üç şeyi belirler: S3 etiketi, S5b cümle setinin kurulup kurulmayacağı ve O5 kapısının ikinci koşulunun gücü (bölüm 19.2, 19.3).
2. **Vikisözlük (CC-BY-SA) verisi.** Sözlük paketine Vikisözlük Osmanlıca maddeleri girsin mi? Girerse paket CC-BY-SA olur (atıf + aynı lisans). Girmezse yalnız kamu malı ve Apache/CC-BY kaynaklar kalır; kapsama daha düşük olur.
3. **Varsayılan katman.** Panel ilk açılışta hangi katmanı göstersin: Günümüz Türkçesi (okuması kolay, taslak) mı, Latin harfli (daha güvenilir) mi? Önerim: Latin harfli; Günümüz tek dokunuşta.

## 19. Builder-check kararları

Builder check on soru sordu. Her soru üç gruptan birine girdi:
- **Projede cevaplı:** cevap kod veya planlardan alındı.
- **(benim kararım):** küçük teknik karar. Kullanıcı değiştirebilir.
- **Kullanıcıya:** bölüm 18'de durur. Cevap uydurulmadı.

### 19.1 Sözlük çiftlerinin kaynağı (benim kararım)
Sorun: Arap yazımı ↔ Latin okunuş çiftinin tek gerçek kaynağı Redhouse 1890. Taraması kendi OCR'ımızla okunur. O2 sırasında bu OCR zayıftır (sıfır atış, tahmini CER %10–25).

Kaynak sırası:
0. **Kaynak denetimi (O0).** `Ottoman2Turkish_dictionary` indirilir ve incelenir. Arap harfli biçim içeriyor mu, lisans dosyası ne diyor? Sonuç DECISIONS'a yazılır. Arap biçim yoksa bu kaynak yalnız anlam ve sadeleştirme için kullanılır; `forms.fst` anahtarı vermez.
1. **Redhouse 1890.** O0'da somut tarama seçilir: Internet Archive veya HathiTrust öğe kimliği, kullanım koşulu, sayfa aralığı ve SHA-256 `tools/ota/sources.json` dosyasına yazılır. Kimlik bu belgede uydurulmaz.
   - Latin okunuş ve İngilizce anlam sütunu Latin v5 ile okunur. Bu sütun güvenilirdir.
   - Arap harfli baş kelime Osmanlıca tanıyıcı ile okunur. Kelime güveni OK olan madde "doğrulanmış aday" olur. CHECK olan madde "doğrulanmadı" bayrağıyla girer.
   - Elle kontrol: rastgele %5 örnek. Kabul: madde hata oranı ≤ %10. Aşılırsa Redhouse maddeleri hepsi "doğrulanmadı" bayrağıyla girer ve sonuç DECISIONS'a yazılır.
2. **Yedek yol: LATOC → kural tabanlı Arap yazımı.** LATOC (CC-BY-4.0) Latin kelimeleri TurkicNLP (Apache-2.0) ile Arap harfine çevrilir. Bu yazım yaklaşıktır. Bu yolla gelen çift her zaman "doğrulanmadı" bayrağı taşır. Tek başına OK düzeyi veremez (bölüm 19.4).
   - TurkicNLP üçüncü taraf koddur. Önce incelenir, sabit commit ile yalnız geliştirme makinesinde çalışır. Uygulamaya girmez. Lisans ve commit manifest'e yazılır.
   - Redhouse çifti ile çakışırsa Redhouse önce gelir.
3. **Zaman sınırı.** O2 sözlük üretimi için en çok 4 saat ajan çalışması ayrılır. Sınırda ne çıktıysa o sürüm gönderilir.
   - Madde sayısı için alt sınır yoktur. 20 bin bir hedeftir, kapı değildir.
   - Gerçek sayılar yazılır: madde sayısı, doğrulanmış pay, S5a kapsama oranı.
   - Kapsama düşükse daha çok kelime GUESS ve CHECK olur. Arayüz bunu zaten dürüstçe gösterir. Kapı yalnız hatalı OK oranıdır.

### 19.2 Aktarım doğru metninin bağımsızlığı (benim kararım)
Sorun: "bizim aktarımımız, sözlükle doğrulanmış" doğru metni döngüseldir. Kendi çıktımızı kendi çıktımızla ölçer.

Karar:
- **S5a (kapı):** Redhouse'tan, sözlük üretimine **girmeyen** 2.000 madde ayrılır. Seçim sabit tohumla rastgeledir. Yalnız baş kelimesi OK okunmuş maddeler alınır. Doğru metin Redhouse'un kendi okunuşudur (sade Latin'e mekanik çevrilmiş). Bu, bizim aktarımımızdan bağımsızdır.
  - Ölçülen: hatalı OK oranı (kapı ≤ %5), kelime CER, GUESS ve CHECK oranı.
  - Ayrılan maddeler pakete hiç girmez. Böylece sözlük kendini ezberden ölçmez; MORPH ve RULE yolu sınanır.
- **S2 (bağımsız, uçtan uca):** Akis Latin doğru metni görüntü → Latin hattını ölçer. Arap doğru metni yoktur. Raporlanır.
- **S5b (cümle):** Kullanıcı cevabı: insan doğrulayıcı yok (bölüm 19.11). S5b kurulmaz. İleride bir doğrulayıcı çıkarsa kurulur; doğrulayıcı Latin metni kendisi yazar veya düzeltir. Kendi çıktımız yalnız regresyon seti olur; doğruluk sayısı olarak raporlanmaz.
- Latin baskısı kamu malı olan eserler aday olarak taranır. Türkiye'de telif yazarın ölümünden 70 yıl sonra biter; modern Latin baskılar genelde telifli. Uygun eser bulunursa S5b'ye eklenir, bulunmazsa bu not DECISIONS'a yazılır.

### 19.3 S3 sayfa seti ve O5 kapısı (benim kararım)
- Seçim kuralı (O0): LoC `amedhamid2` ve Internet Archive'dan 30–50 sayfa. En az 5 farklı eser. Basım yılı 1870–1928. Temiz matbu Nesih. Tablo, harita ve hat levhası yok. Her eserden en çok 10 sayfa.
- Öğe kimlikleri, sayfa numaraları ve SHA-256 `eval-data/ota/s3/manifest.json` dosyasına yazılır. Manifest depoya girer; görüntüler girmez. Kimlikler bu belgede uydurulmaz.
- Doğru metin (kullanıcı cevabı, bölüm 19.11): insan doğrulayıcı yok. Ajanlar doğru metni sözlüklerden (Redhouse, Kâmûs-ı Türkî, Vikisözlük) ve aynı eserin Latin harfli kamu malı baskılarından kurar; OCR adayı yalnız başlangıç taslağıdır. Set "insan doğrulaması yok" etiketi alır.
- O5 kapısı iki koşuldur:
  1. S2 uçtan uca CER'de tabana göre ≥ %30 göreli iyileşme. Akis doğru metni bağımsızdır. Aktarım aynı sürümde sabit tutulur.
  2. S3'te CER ≤ %8. Sonuç "insan doğrulaması yok" etiketiyle yazılır ve zayıf kanıt sayılır.
- Akis test bölümü eğitime girmez.

### 19.4 Puanlama ve düzey kuralı (benim kararım)
**Sıklık.** LATOC sayımı Latin biçim başınadır. Kayıtta `freq = min(65535, round(1000 × ln(1 + sayım)))`. Bir Latin biçim birden çok Arap biçime karşılık geliyorsa her Arap biçimin kaydı aynı sayımı alır. Bölme yapılmaz. Gerekçe: sıralama yalnız aynı Arap biçimin adayları arasında yapılır; eşyazımlı Latin biçimler bu sıralamayı etkilemez.

**Aday puanı** (0–1, aynı belirtecin adayları arasında):
- Sözlük adayı: `pay = freq_i / Σ freq`. Tüm `freq` sıfırsa adaylar eşit pay alır.
- Kaynak önceliği puanla karışmaz. Önce gelen katman kazanır: USER → kalıplaşmış tamlama → LEXICON → MORPH → RULE. Alt katman yalnız üst katman aday üretmezse çalışır.
- İzafet adayı ("-ı/-i" ekli) puanı × 0,6. Tamlama eşleşmesi varsa bu ceza uygulanmaz.

**Düzey:**
| Durum | Düzey |
|---|---|
| USER | OK |
| LEXICON, tek aday veya en iyi pay ≥ 0,75 | OK |
| LEXICON, en iyi pay < 0,75 ("fark küçük") | CHECK |
| Seçilen kayıt "doğrulanmadı" bayraklı | en iyi CHECK |
| MORPH, kök OK düzeyinde, tek ek çözümlemesi | OK |
| MORPH, birden çok çözümleme veya kök CHECK | CHECK |
| İzafet eki eklenmiş | CHECK |
| RULE | GUESS |
| OCR düzeyi CHECK | en iyi CHECK |

MORPH sıralaması: en uzun kök önce, sonra daha az ek, sonra kök sıklığı.

**İzafet tespiti:** yalnız iki kelimenin ikisi de sözlükte ve kökeni AR, FA veya MIX ise. Sözlükte olmayan kelimede köken bilinmez; izafet adayı üretilmez.

**RULE yolu:**
- Kalın/ince: kelimede ق ص ض ط ظ غ خ varsa kalın; yoksa ince. ح ve ع tek başına karar vermez.
- Yazılmayan ünlü: iki ünsüz arasında ünlü harfi (ا و ی ه) yoksa uyumlu dar olmayan ünlü (a/e) konur.
- Adaylar: (1) a/e ile, (2) ı/i ile, (3) و ve ی için ikinci okunuş (o/u, ı/i). En çok 4 aday. Tümü GUESS.

### 19.5 Paket dosya biçimleri (benim kararım)
Ortak kurallar:
- Tüm tamsayılar little-endian. Metin UTF-8. Metin önekli: `u16` bayt uzunluğu + baytlar.
- Diziler: `u8` öğe sayısı + öğeler (en çok 255).
- `manifest.json` alanı `formatVersion: "1.0"`. Okuyucu ana sürümü bilmiyorsa paketi açmaz: "Bu sözlük sürümü desteklenmiyor. Uygulamayı güncelleyin." Ara sürüm yalnız kayıt sonuna alan ekler; eski okuyucu bu alanları atlar.

**`records.bin`:**
```
başlık:  magic "OTAR" (4 B) · u16 ana sürüm · u16 ara sürüm · u32 kayıt sayısı
dizin:   u32[kayıt sayısı]  her kaydın dosya içi bayt konumu
kayıt:   u16 kayıt uzunluğu (bu alan hariç)
         u8  bayraklar: bit0 güvenli değiştirme · bit1 doğrulanmadı · bit2 akademik okunuş var · bit3 pos var
         u8  köken: 0 bilinmiyor · 1 AR · 2 FA · 3 TR · 4 MIX
         u8  uyum: 0 bilinmiyor · 1 KALIN · 2 İNCE
         u16 freq
         dizi<metin> latin
         metin latinScholarly   (bit2 varsa)
         u8 pos                 (bit3 varsa)
         dizi<metin> modern     (en çok 3)
         metin gloss
         dizi<u8> sourceIds
```
**`forms.fst` ve `phrases.fst`:** değer `u64 = (ilk kayıt sırası << 8) | kayıt sayısı`. Aynı anahtarın kayıtları `records.bin` içinde ardışıktır. Kayıt sayısı 1–255.

**`suffixes.tsv`:** UTF-8, sekmeyle ayrılmış, başlık satırlı. Sütunlar: `arabic` · `latin` (virgülle; ör. `lar,ler`) · `harmony` (`A2` = a/e, `I4` = ı/i/u/ü, `NONE`) · `slot` (1 çoğul, 2 iyelik, 3 hâl, 4 ek-fiil/bildirme, 5 soru) · `after` (izin verilen önceki slotlar, virgülle; boşsa yalnız kökten sonra). Sıra kısıtı: bir ek yalnız `after` listesindeki slottan sonra gelebilir.

**`langid.bin`:** magic "OTAI" · u16 ana sürüm · u16 ara sürüm · u8 sınıf sayısı (4: ota, fa, ar, ur) · sınıf başına `f32` önsel log olasılık · 1–4 harf n-gram FNV-1a ile 2^16 kovaya karıştırılır · kova başına sınıf başına `i8` nicelenmiş log olasılık (ölçek manifest'te). Boyut ≈ 256 KB.

Ayrıştırıcı her uzunluğu dosya sınırına karşı denetler. Bulanık test bu sözleşmeye göre yazılır.

### 19.6 Paket teslimi ve özetler (projede cevaplı + benim kararım)
Projede cevaplı: `PackDigests` URL ile anahtarlıdır, boyut + SHA-256 tutar ve APK varlığındadır. `PackInstaller` zip açar ve dışarı kaçan girdiyi reddeder. Tarama Task 18 aynı yayın desenini kullanır.

Karar:
- Her Osmanlıca paket tek zip dosyasıdır (`ota_lex_v1.zip`, `ota_rec_v1.zip`, `ota_rika_v1.zip`).
- Zip'in özeti `pack_digests.json` içindedir. Zip içindeki dosyaların özetleri `manifest.json` içindedir. Açılıştan sonra denetlenir; uyuşmazlıkta paket silinir.
- Sıra: paket yerelde üretilir → özet hesaplanır → kullanıcıya gösterilir → onay → Release'e yükleme → geri indirip özet karşılaştırma → `pack_digests.json` girdisi ve `OttomanPacks` URL'si eklenir.
- Onay yoksa APK bu paketin girdisini taşımaz. `OttomanPacks` paketi "yayın bekliyor" gösterir; İndir düğmesi yoktur. Uygulama paketsiz yolla çalışır.
- Sonuç: v1'de paket güncellemesi APK sürümüne bağlıdır. Yeni paket yeni APK ile gelir. Bu kabul edilir; ayrı imzalı katalog ileride ayrı karar olur.

### 19.7 Tarayıcı ek yerleri ve RTL sıra (projede cevaplı + benim kararım)
Projede cevaplı: `PageRecognizer`, `RecognizedPage`, `TurkishWordListPack` ve şerit tabanlı tanıma yolu develop'ta henüz yok. Bunlar tarama planının Task 12, 13, 14 ve 18 görevleridir. Kullanıcının sırası tarama → Osmanlıca olduğu için O0 bu görevler bittikten sonra başlar. Bölüm 6 buna göre düzeltildi.

Karar (RTL satır):
- `bidi_reorder_rtl_line` private ve `reverse_visual_to_logical` `pub(crate)`. Upstream'e dokunulmaz. Eşdeğeri `ota/ocr.rs` içinde yazılır.
- `recognize_strip_firings` çıktısı görsel sırada kalır. Her `StripChar` kendi `at` konumunu korur.
- Kelimeler görsel sırada boşluk harfinden bölünür.
- Kelime kutusu: kelimenin en küçük ve en büyük `at` değeri arası, iki yanda yarım harf genişliği pay (satır medyan harf aralığının yarısı). Dikeyde şerit yüksekliği.
- Kelime güveni: kelimedeki en düşük harf puanı (bölüm 8.3).
- Mantıksal sıra: kelime dizisi ters çevrilir, her kelimenin harfleri ters çevrilir. Avrupa ve Arap-Hint rakam koşuları kendi içinde soldan sağa kalır. Harf ↔ kutu eşlemesi bizim dizinimizle tutulur; 1:1 hiza bozulmaz.
- Test: rakam koşulu RTL satır, tek harfli kelime, boş şerit.

### 19.8 Room sürümü ve alanlar (benim kararım)
- Sürüm numarası birleştirme anında atanır. Osmanlıca göçü, develop'taki son sürümün bir fazlasıdır. O1 başında `OkumaHaneDatabase.version` okunur. Başka bir iş (R1–R7, M5–M7) önce şema değiştirmişse numara kayar. Göç testi zinciri baştan sona (1 → son) çalışır.
- Tüm Osmanlıca şema tek göçtedir ve O1'de eklenir; kalite kapısı ayarı O1'de gerekir.
- `book_settings.layer` ikiye ayrıldı: `otaLayer` (metin enum) ve `trustTextLayer` (0/1). JSON yok.
- `wordLevels` ve `gate` mevcut `page_texts.json` JSON sütunu içindedir. Yeni sütun yok. Eski satırda alan yoksa "bilinmiyor" sayılır.

### 19.9 Rika bellek kapısı ve O6 kabulü (benim kararım)
- Sabit "≥ 1,5 GB boş" eşiği kaldırıldı. Kapı: iş başında boş bellek ≥ ölçülen tepe + 300 MB. Tepe O6'da ölçülür ve pakete yazılır.
- O6 kabulü için yeterli ölçüm:
  1. Host: S6 üzerinde CER, satır süresi ve tepe bellek.
  2. Emülatör 5554 (tabA9, 4 GB yapılandırma): sayfa başında boş bellek, tepe PSS, kapının geçip geçmediği. Uygulama, anlatım ve OCR önbellekleri bırakılmış durumda.
  3. Gerçek Tab A9: "bekliyor" olarak yazılır.
- Emülatörde kapı geçmezse sonuç "Tab A9'da desteklenmiyor" olur. Bu geçerli bir O6 sonucudur. Arayüz bu cihazda Rika seçeneğini açıklamasıyla gösterir ama paketi indirtmez.

### 19.10 Ayet, beyit ve alıntı işareti (benim kararım)
- Paket yokken de çalışır. Kural sezgisi (bölüm 8.1) yeterlidir. `langid.bin` varsa kararsız cümlede o çalışır.
- Ek ipucu: harflerin ≥ %30'u harekeliyse cümle Arapça alıntı (çoğunlukla ayet) sayılır.
- Cümle alıntı sayılır: en az 3 kelime ve kelimelerin ≥ %60'ı AR veya FA ipucu taşır.
- Karışık cümle (eşiğin altında) alıntı sayılmaz. Tümü aktarılır. Tanınmayan Arapça kelime RULE ile GUESS olur. Metin kaybolmaz.
- Metin hiçbir zaman silinmez. Alıntı cümle üç katmanda da orijinaliyle görünür ve not taşır.
- Kullanıcı uzun basışla "Alıntı değil" der. Kayıt `ota_fixes(layer = QUOTE_OFF)`. Cümle aktarılır ve okunur.
- Test: ayet içeren sentetik paragraf, Farsça beyit, %50 karışık cümle, paketsiz durum.

### 19.11 Kullanıcı cevapları (bölüm 18)
1. **Gerçek baskı doğru metni:** İnsan doğrulayıcı yok. S3 doğru metnini ajanlar sözlüklerden ve Latin harfli kamu malı baskılardan kurar. Her S3 sayısı "insan doğrulaması yok" etiketi taşır ve zayıf kanıt sayılır. S5b kurulmaz; ileride doğrulayıcı çıkarsa kurulur. Doğrulayıcı dalı (seçenek a) kaldırıldı.
2. **Vikisözlük:** Vikisözlük (CC-BY-SA) Osmanlıca maddeleri sözlük paketine girebilir. Girdiğinde paket CC-BY-SA olur: atıf metni paket `manifest.json`'da, Release notunda ve Lisanslar envanterinde yer alır. Kaynak önceliği Redhouse > Vikisözlük > yedek çift. S5a anahtarları Vikisözlük'ten de çıkarılır.
3. **İlk katman:** Panel ilk açılışta Latin harfli katmanı gösterir. Arayüz tasarımı kullanıcı tarafından ajana bırakıldı; bu ajanın tasarım kararıdır. Günümüz Türkçesi tek dokunuşta.

### 19.12 Spec değişikliği: sözlük paketi yokken anlatım (Task 18, denetleyici kararı 2026-12-26)
- Önceki hüküm (plan Task 18): sözlük paketi yoksa anlatım `MissingPackException(kind = TRANSLATION)` verir, panel paket kartı gösterir.
- Yeni hüküm: anlatım motorun yazım kurallarıyla yaptığı Latin harfli ve Günümüz okunuşlarını okur. Her cümle `NarrationItem.guessedReading = true` taşır. Çubuk, bu cümle okunurken ya da hazırlanırken "Sözlük paketi yok; okunuşlar tahminidir." (İngilizce "No lexicon pack; readings are estimates.") notunu gösterir. Not kibar canlı bölgedir; TalkBack bir kez okur.
- Neden: sözlük paketi henüz yayımlanamaz, kalite kapıları geçmiyor. Paket kartı bugün indirilemeyen bir paketi isterdi; Osmanlıca kitap hiç dinlenemezdi. Kural okunuşu düşük kalitelidir ama Arap harfi okunmaz, metin kaybolmaz ve not dinleyiciye bunu söyler.
- Değişmeyen: motor hiç çalışamıyorsa sayfa `OttomanReadingFailedException` ile durur. Panelin paket kartı ve düşük kalite notu (bölüm 10.5, Task 15) anlatımdan bağımsızdır. Paket kurulunca sonraki sayfa sözlükle okunur ve not kalkar.
- Test: `NarrationScriptTest.missingLexiconStillReadsRuleReadings` (plan adı `missingLexiconRaisesMissingPack` yerine), `OttomanLayersTest.narrationMarksRuleReadingsAsGuessedWithoutTheLexicon`, `NarrationBarGuessedReadingTest`; emülatörde `OttomanNarrationTest.latinNarrationWithoutTheLexiconKeepsThePaneInStepAndSaysReadingsAreGuessed` (paket kenara alınır; duyulan her cümle paneldeki Latin satırıyla aynı ve işaretli, sayfa görüntüsünde kaynak kutuları, çubukta not).
